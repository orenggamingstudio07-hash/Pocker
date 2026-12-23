import { Client, type IMessage, type StompSubscription } from '@stomp/stompjs'
import { actionDestination, errorsQueueDestination, gameQueueDestination, WS_RECONNECT_MAX_MS, WS_RECONNECT_MS } from '@/constants/websocket'
import { useAuthStore } from '@/store/authStore'
import { useGameStore } from '@/store/gameStore'
import type { GameActionRequest } from '@/types/game'
import type { WsMessage } from '@/types/ws'
import { wsBrokerUrl } from '@/utils/env'
import { getDeviceId } from '@/utils/deviceId'
import { newActionRequestId } from '@/utils/requestId'
import { fetchWalletBalance } from '@/api/wallet'

const WALLET_SETTLEMENT_EVENTS = new Set<string>([
  'HAND_COMPLETED',
  'POT_AWARDED',
  'PLAYER_LEFT',
  'TOURNAMENT_COMPLETED',
])
const WALLET_REFRESH_COOLDOWN_MS = 8_000

let walletRefresh: Promise<unknown> | null = null
let walletRefreshQueued = false
let lastWalletRefreshAt = 0
function refreshOperatorWallet(): void {
  if (!useAuthStore.getState().launch || useAuthStore.getState().sessionBlocked) return
  const now = Date.now()
  if (now - lastWalletRefreshAt < WALLET_REFRESH_COOLDOWN_MS) return
  if (walletRefresh) { walletRefreshQueued = true; return }
  lastWalletRefreshAt = now
  walletRefresh = fetchWalletBalance().catch(() => undefined).finally(() => {
    walletRefresh = null
    if (walletRefreshQueued) { walletRefreshQueued = false; refreshOperatorWallet() }
  })
}

function applyMessage(raw: IMessage): void {
  const payload = JSON.parse(raw.body) as WsMessage
  if (payload.type === 'ERROR') {
    if (useAuthStore.getState().launch && ['OPERATOR_SESSION_EXPIRED', 'UNAUTHORIZED'].includes(payload.code ?? '')) {
      useAuthStore.getState().blockOperatorSession()
    }
    const code = payload.code ?? 'INVALID_GAME_ACTION'
    useGameStore.getState().setLastError({
      code,
      message: payload.message ?? 'Invalid game action.',
    })
    if (code === 'DEVICE_REPLACED') {
      gameSocket.markReplaced()
    }
    return
  }
  if (payload.state) {
    useGameStore.getState().setGameState(payload.state)
    if (WALLET_SETTLEMENT_EVENTS.has(payload.type)) {
      refreshOperatorWallet()
    }
  }
  if (payload.clock) useGameStore.getState().setBlindClock(payload.clock)
  if (payload.leaderboard) useGameStore.getState().setLeaderboard(payload.leaderboard)
  if (payload.assignment) useGameStore.getState().setAssignment(payload.assignment)
}

export class GameSocket {
  private client: Client | null = null
  private tableId: string | null = null
  private token: string | null = null
  private tableSubscription: StompSubscription | null = null
  private subscribedTable: string | null = null
  private errorSubscription: StompSubscription | null = null
  private manualClose = false
  private sessionStarted = false
  private pending: Promise<void> | null = null
  private onReady: (() => void) | null = null
  private reconnectDelay = WS_RECONNECT_MS

  get connected(): boolean {
    return this.client?.connected === true
  }

  setOnReady(handler: (() => void) | null): void {
    this.onReady = handler
  }

  connect(token: string): Promise<void> {
    this.token = token
    this.manualClose = false
    if (this.client?.connected) {
      this.subscribeActive()
      return Promise.resolve()
    }
    if (this.client) {
      this.client.reconnectDelay = WS_RECONNECT_MS
      return this.pending ?? Promise.resolve()
    }
    useGameStore.getState().setConnectionStatus('connecting')
    this.reconnectDelay = WS_RECONNECT_MS
    this.pending = new Promise((resolve, reject) => {
      const client = new Client({
        brokerURL: wsBrokerUrl(),
        reconnectDelay: WS_RECONNECT_MS,
        heartbeatIncoming: 5_000,
        heartbeatOutgoing: 5_000,
        heartbeatToleranceMultiplier: 3,
        beforeConnect: () => {
          if (useAuthStore.getState().sessionBlocked) {
            this.manualClose = true
            client.reconnectDelay = 0
            throw new Error('Your operator session has expired.')
          }
          const latest = useAuthStore.getState().token ?? this.token
          if (!latest) {
            this.manualClose = true
            client.reconnectDelay = 0
            throw new Error('Sign in before connecting to a table.')
          }
          this.token = latest
          client.connectHeaders = {
            Authorization: `Bearer ${latest}`,
            'X-Device-Id': getDeviceId(),
          }
        },
        onConnect: () => {
          this.reconnectDelay = WS_RECONNECT_MS
          client.reconnectDelay = WS_RECONNECT_MS
          useGameStore.getState().setConnectionStatus('connected')
          this.subscribeActive()
          if (this.sessionStarted) {
            this.onReady?.()
          }
          this.sessionStarted = true
          resolve()
        },
        onStompError: (frame) => {
          const message = frame.headers['message'] ?? 'Authentication is required.'
          this.manualClose = true
          client.reconnectDelay = 0
          useGameStore.getState().setConnectionStatus('error')
          useGameStore.getState().setLastError({ code: 'UNAUTHORIZED', message })
          if (useAuthStore.getState().launch) useAuthStore.getState().blockOperatorSession()
          this.disconnectClient(true)
          reject(new Error(message))
        },
        onWebSocketClose: () => {
          this.tableSubscription = null
          this.subscribedTable = null
          this.errorSubscription = null
          if (this.manualClose) {
            if (useGameStore.getState().connectionStatus !== 'error') {
              useGameStore.getState().setConnectionStatus('disconnected')
            }
            return
          }
          this.reconnectDelay = Math.min(this.reconnectDelay * 2, WS_RECONNECT_MAX_MS)
          client.reconnectDelay = this.reconnectDelay
          useGameStore.getState().setConnectionStatus('reconnecting')
        },
      })
      this.client = client
      client.activate()
    })
    return this.pending.finally(() => {
      this.pending = null
    })
  }

  subscribeTable(tableId: string): void {
    this.tableId = tableId
    if (this.client?.connected) {
      this.subscribeActive()
    }
  }

  reconnectNow(): void {
    if (this.manualClose || this.pending || useAuthStore.getState().sessionBlocked) return
    const latest = useAuthStore.getState().token ?? this.token
    if (!latest) return
    if (this.client?.connected) {
      if (this.sessionStarted) this.onReady?.()
      return
    }
    this.reconnectDelay = WS_RECONNECT_MS
    if (this.client) {
      const staleClient = this.client
      this.client = null
      staleClient.reconnectDelay = 0
      void Promise.resolve(staleClient.deactivate()).finally(() => {
        if (!this.manualClose && !this.client) {
          void this.connect(latest).catch(() => { /* onWebSocketClose retries */ })
        }
      })
      return
    }
    void this.connect(latest).catch(() => { /* onWebSocketClose retries */ })
  }

  sendAction(tableId: string, request: GameActionRequest): void {
    if (useAuthStore.getState().sessionBlocked) throw new Error('Your operator session has expired.')
    if (!this.client?.connected) {
      throw new Error('WebSocket is not connected.')
    }
    this.client.publish({
      destination: actionDestination(tableId),
      headers: {
        'X-Device-Id': getDeviceId(),
      },
      body: JSON.stringify({
        action: request.action,
        amount: request.amount ?? null,
        indices: request.indices ?? null,
        requestId: request.requestId ?? newActionRequestId(),
        actionVersion: request.actionVersion,
      }),
    })
  }

  markReplaced(): void {
    this.manualClose = true
    if (this.client) {
      this.client.reconnectDelay = 0
    }
    useGameStore.getState().setConnectionStatus('disconnected')
  }

  disconnect(): void {
    this.manualClose = true
    this.sessionStarted = false
    this.tableId = null
    this.token = null
    this.onReady = null
    this.disconnectClient(true)
  }

  private disconnectClient(deactivate: boolean): void {
    try {
      if (this.client?.connected) {
        this.tableSubscription?.unsubscribe()
      }
    } catch {
      // ignore
    }
    try {
      if (this.client?.connected) {
        this.errorSubscription?.unsubscribe()
      }
    } catch {
      // ignore
    }
    this.tableSubscription = null
    this.subscribedTable = null
    this.errorSubscription = null
    const client = this.client
    this.client = null
    if (client && deactivate) {
      client.reconnectDelay = 0
      void client.deactivate()
    }
  }

  private subscribeActive(): void {
    if (!this.client?.connected) {
      return
    }
    if (!this.errorSubscription) this.errorSubscription = this.client.subscribe(errorsQueueDestination(), applyMessage)
    if (this.subscribedTable === this.tableId) return
    try {
      if (this.client?.connected) {
        this.tableSubscription?.unsubscribe()
      }
    } catch {
      // ignore
    }
    this.tableSubscription = null
    this.subscribedTable = this.tableId
    if (this.tableId) {
      this.tableSubscription = this.client.subscribe(gameQueueDestination(this.tableId), applyMessage, {
        'X-Device-Id': getDeviceId(),
      })
    }
  }
}

export const gameSocket = new GameSocket()
