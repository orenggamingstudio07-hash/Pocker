import { useCallback, useEffect, useRef, useState, type CSSProperties } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import {
  ArrowLeft,
  Check,
  Coins,
  DoorOpen,
  History,
  KeyRound,
  Layers,
  Link2,
  Minus,
  Pencil,
  Play,
  Plus,
  RotateCw,
  Trophy,
  Users,
  UsersRound,
  X,
} from 'lucide-react'
import { ensureGuestSession } from '@/api/auth'
import { ApiRequestError } from '@/api/errors'
import { cancelMatchmaking, getMatchmakingTicket, joinMatchmaking } from '@/api/matchmaking'
import { createPrivateRoom, getActiveTable, joinTableByCode, previewRoomByCode } from '@/api/tables'
import { fetchWalletBalance } from '@/api/wallet'
import { soundEngine } from '@/audio/soundEngine'
import { LandscapeGate, useLandscapeGate } from '@/components/table/LandscapeGate'
import { isVariantLockedApp, lockedPokerVariant, showTournamentsInApp } from '@/config/variantApp'
import { fetchPlatformFeatureFlags } from '@/api/config'
import { paths } from '@/constants/paths'
import { tryLockLandscape } from '@/hooks/useRequiresLandscape'
import { FullscreenToggle } from '@/royal/FullscreenToggle'
import { SoundToggle } from '@/royal/SoundToggle'
import {
  LaurelSprig,
  SetupHeaderCrest,
} from '@/royal/RoyalLobbyArt'
import { RoyalPokerLogo } from '@/royal/RoyalPokerLogo'
import { WalletModal } from '@/royal/WalletModal'
import {
  BLIND_TIERS,
  buyInFor,
  POKER_VARIANT_ART,
  variantTitle,
  type PokerVariantArt,
} from '@/royal/pokerVariants'
import { useProfileStore, type TableConfig } from '@/royal/profileStore'
import { useAuthStore } from '@/store/authStore'
import type { RoomPreview, TableDetail } from '@/types/api'
import { apiErrorMessage } from '@/utils/apiError'
import { PLAYER_CHARACTERS, photoForCharacter } from '@/utils/avatarUtils'
import { formatChipCount } from '@/utils/cards'
import { exitOperatorGame, formatWalletAmount } from '@/utils/operatorLaunch'

type LobbyScreenProps = {
  initialVariant?: string
}

function StakeStepper({
  value,
  label,
  onMinus,
  onPlus,
  minusDisabled,
  plusDisabled,
}: {
  value: string
  label: string
  onMinus: () => void
  onPlus: () => void
  minusDisabled: boolean
  plusDisabled: boolean
}) {
  return (
    <div className="cr-setup-stepper">
      <button type="button" className="cr-setup-step-btn" aria-label={`Lower ${label}`} disabled={minusDisabled} onClick={onMinus}>
        <Minus size={13} strokeWidth={3} />
      </button>
      <div className="cr-setup-step-val">{value}</div>
      <button type="button" className="cr-setup-step-btn" aria-label={`Raise ${label}`} disabled={plusDisabled} onClick={onPlus}>
        <Plus size={13} strokeWidth={3} />
      </button>
    </div>
  )
}

function StepProgressTracker() {
  return (
    <div className="cr-step-tracker">
      <div className="cr-step-label">
        Step 2 of 2: <strong>Configure Table</strong>
      </div>
      <div className="cr-step-progress" aria-hidden>
        <span className="cr-step-node">
          <Check size={10} strokeWidth={3.2} />
        </span>
        <span className="cr-step-line" />
        <span className="cr-step-node cr-step-node--active">2</span>
      </div>
    </div>
  )
}

function StakeNavRight({ variant, variantLocked }: { variant: string; variantLocked: boolean }) {
  const { simulatedLandscape, toggleFlip } = useLandscapeGate()
  return (
    <div className="cr-setup-nav-right">
      <Link
        to={variantLocked ? paths.history : paths.variantHistory(variant)}
        className="cr-setup-pill-btn"
        onClick={() => soundEngine.play('click')}
      >
        <History size={14} />
        <span>History</span>
      </Link>
      {simulatedLandscape && (
        <button
          type="button"
          onClick={() => {
            soundEngine.play('click')
            toggleFlip()
          }}
          className="cr-setup-pill-btn"
          style={{ width: '34px', padding: 0, justifyContent: 'center', borderRadius: '9px' }}
          title="Flip orientation 180°"
          aria-label="Flip screen 180 degrees"
        >
          <RotateCw size={14} />
        </button>
      )}
      <SoundToggle compact />
      <FullscreenToggle compact />
    </div>
  )
}

function VariantBanner({ art, onSelect }: { art: PokerVariantArt; onSelect: () => void }) {
  return (
    <button
      type="button"
      className="cr-shield-btn"
      aria-label={variantTitle(art.id)}
      onClick={onSelect}
    >
      <img
        src={art.image}
        alt=""
        className="cr-shield-img"
        draggable={false}
      />
    </button>
  )
}

export function LobbyScreen({ initialVariant }: LobbyScreenProps) {
  const navigate = useNavigate()
  const profileName = useProfileStore((state) => state.displayName)
  const launch = useAuthStore(state => state.launch)
  const displayName = launch?.username ?? profileName
  const setDisplayName = useProfileStore((state) => state.setDisplayName)
  const avatarId = useProfileStore((state) => state.avatarId)
  const setAvatarId = useProfileStore((state) => state.setAvatarId)
  const lastConfig = useProfileStore((state) => state.lastConfig)
  const setLastConfig = useProfileStore((state) => state.setLastConfig)
  const rematchPending = useProfileStore((state) => state.rematchPending)
  const setRematchPending = useProfileStore((state) => state.setRematchPending)

  const lockedVariant = lockedPokerVariant()
  const variantLocked = isVariantLockedApp()
  const lockedArt = lockedVariant ? POKER_VARIANT_ART.find((variant) => variant.id === lockedVariant) : null
  const knownVariant =
    Boolean(lockedVariant) || POKER_VARIANT_ART.some((variant) => variant.id === initialVariant)
  const defaultVariant = lockedVariant ?? (knownVariant ? initialVariant! : (lastConfig?.variant ?? 'TEXAS_HOLDEM'))
  const [currentPage, setCurrentPage] = useState<'INTRO' | 'SELECT_VARIANT' | 'CONFIGURE_TABLE'>(
    variantLocked ? 'INTRO' : knownVariant ? 'CONFIGURE_TABLE' : 'SELECT_VARIANT',
  )
  const [selectedVariant, setSelectedVariant] = useState(defaultVariant)
  const [selectedPlayers, setSelectedPlayers] = useState(lastConfig?.maxPlayers === 2 ? 2 : 6)
  const [tierIndex, setTierIndex] = useState(() => {
    const saved = BLIND_TIERS.findIndex((tier) => tier.bigBlind === lastConfig?.bigBlind)
    const defaultTier = BLIND_TIERS.findIndex((tier) => tier.bigBlind === 20)
    return saved >= 0 ? saved : Math.max(0, defaultTier)
  })
  const [localName, setLocalName] = useState(displayName)
  const [isEditingName, setIsEditingName] = useState(false)
  const [characterOpen, setCharacterOpen] = useState(false)
  const [isMatchmaking, setIsMatchmaking] = useState(false)
  const [rematchNotice, setRematchNotice] = useState(false)
  const [mmQueueTime, setMmQueueTime] = useState(0)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const walletBalance = useAuthStore(state => state.walletBalance)
  const setWalletBalance = useAuthStore(state => state.setWalletBalance)
  const [walletOpen, setWalletOpen] = useState(false)
  const [isCreatingRoom, setIsCreatingRoom] = useState(false)
  const [joinOpen, setJoinOpen] = useState(false)
  const [joinCode, setJoinCode] = useState('')
  const [joinErrorMsg, setJoinErrorMsg] = useState<string | null>(null)
  const [isPreviewingRoom, setIsPreviewingRoom] = useState(false)
  const [roomPreview, setRoomPreview] = useState<RoomPreview | null>(null)
  const [isJoiningRoom, setIsJoiningRoom] = useState(false)
  const [featureFlags, setFeatureFlags] = useState({ tournamentsEnabled: true, createRoomEnabled: true })

  useEffect(() => {
    let active = true
    const loadFlags = () => {
      void fetchPlatformFeatureFlags().then((flags) => {
        if (active) setFeatureFlags(flags)
      })
    }
    loadFlags()
    window.addEventListener('focus', loadFlags)
    return () => {
      active = false
      window.removeEventListener('focus', loadFlags)
    }
  }, [])
  const [activeTable, setActiveTable] = useState<TableDetail | null>(null)
  const token = useAuthStore((state) => state.token)
  const ticketRef = useRef<string | null>(null)
  const pollRef = useRef<number | null>(null)
  const enqueuingRef = useRef(false)
  const creatingRef = useRef(false)
  const previewingRef = useRef(false)
  const joiningRef = useRef(false)

  const tier = BLIND_TIERS[tierIndex] ?? BLIND_TIERS[1]
  const buyIn = buyInFor(tierIndex)
  const activeTitle = variantTitle(selectedVariant)
  const activeArt = POKER_VARIANT_ART.find((variant) => variant.id === selectedVariant) ?? POKER_VARIANT_ART[0]
  const activeTheme =
    currentPage === 'CONFIGURE_TABLE'
      ? activeArt.theme
      : currentPage === 'INTRO' && lockedArt
        ? lockedArt.theme
        : null

  const refreshWallet = useCallback(async () => {
    try {
      const data = await fetchWalletBalance()
      setWalletBalance(Number(data.balance ?? 0))
    } catch {
      // keep last known balance
    }
  }, [])

  useEffect(() => {
    if (useAuthStore.getState().walletBalance == null) {
      void refreshWallet()
    }
    const timer = window.setInterval(() => {
      if (document.visibilityState === 'visible') {
        void refreshWallet()
      }
    }, 30_000)
    return () => window.clearInterval(timer)
  }, [refreshWallet])

  useEffect(() => {
    if (!token) {
      setActiveTable(null)
      return
    }
    let cancelled = false
    void getActiveTable()
      .then((table) => {
        if (!cancelled) {
          const matchesApp = table && (!lockedVariant || table.variant === lockedVariant)
          setActiveTable(matchesApp ? table : null)
        }
      })
      .catch(() => {
        if (!cancelled) setActiveTable(null)
      })
    return () => {
      cancelled = true
    }
  }, [token])

  const stopPolling = useCallback(() => {
    if (pollRef.current !== null) {
      window.clearInterval(pollRef.current)
      pollRef.current = null
    }
  }, [])

  useEffect(() => stopPolling, [stopPolling])

  useEffect(() => {
    if (!isMatchmaking) {
      setMmQueueTime(0)
      return
    }
    const timer = window.setInterval(() => setMmQueueTime((seconds) => seconds + 1), 1000)
    return () => window.clearInterval(timer)
  }, [isMatchmaking])

  const commitDisplayName = () => {
    setDisplayName(localName)
    setLocalName(useProfileStore.getState().displayName)
    setIsEditingName(false)
  }

  const enterTable = useCallback(
    (tableId: string) => {
      stopPolling()
      ticketRef.current = null
      setIsMatchmaking(false)
      soundEngine.play('deal')
      navigate(paths.game(tableId))
    },
    [navigate, stopPolling],
  )

  const startSearch = useCallback(
    async (config: TableConfig) => {
      if (enqueuingRef.current) return
      enqueuingRef.current = true
      void tryLockLandscape()
      soundEngine.unlock()
      soundEngine.play('match')
      setErrorMsg(null)
      setLastConfig(config)
      stopPolling()
      try {
        await ensureGuestSession()
        const ticket = await joinMatchmaking({ ...config, allowBotFallback: true })
        ticketRef.current = ticket.ticketId
        if (ticket.status === 'MATCHED' && ticket.matchedTableId) {
          enterTable(ticket.matchedTableId)
          return
        }
        setIsMatchmaking(true)
        pollRef.current = window.setInterval(async () => {
          try {
            const current = await getMatchmakingTicket(ticket.ticketId)
            if (current.status === 'MATCHED' && current.matchedTableId) {
              enterTable(current.matchedTableId)
            } else if (current.status === 'CANCELLED' || current.status === 'EXPIRED') {
              stopPolling()
              setIsMatchmaking(false)
              setErrorMsg(
                current.status === 'EXPIRED'
                  ? 'No opponents found. Please try again.'
                  : 'Matchmaking was cancelled. Please try again.',
              )
            }
          } catch {
            // retry on the next poll
          }
        }, 1000)
      } catch (cause: unknown) {
        setIsMatchmaking(false)
        setErrorMsg(apiErrorMessage(cause))
        if (cause instanceof ApiRequestError && cause.code === 'INSUFFICIENT_BALANCE') {
          setWalletOpen(true)
          void refreshWallet()
        }
      } finally {
        enqueuingRef.current = false
      }
    },
    [enterTable, refreshWallet, setLastConfig, stopPolling],
  )

  useEffect(() => {
    if (!rematchPending) return
    const config = useProfileStore.getState().lastConfig
    setRematchPending(false)
    if (!config) return
    const variant = lockedVariant ?? config.variant
    setSelectedVariant(variant)
    setSelectedPlayers(config.maxPlayers === 2 ? 2 : 6)
    setCurrentPage('CONFIGURE_TABLE')
    setRematchNotice(true)
    void startSearch({ ...config, variant })
  }, [rematchPending, setRematchPending, startSearch, lockedVariant])

  useEffect(() => {
    if (!isMatchmaking) setRematchNotice(false)
  }, [isMatchmaking])

  const handlePlay = () => {
    if (walletBalance != null && walletBalance < buyIn) {
      setErrorMsg(`Insufficient balance. Need ${formatWalletAmount(buyIn, launch)} to buy in.`)
      setWalletOpen(true)
      return
    }
    void startSearch({
      variant: selectedVariant,
      smallBlind: tier.smallBlind,
      bigBlind: tier.bigBlind,
      maxPlayers: selectedPlayers,
      startingChips: buyIn,
    })
  }

  const handleCreateRoom = async () => {
    if (creatingRef.current || isMatchmaking || isJoiningRoom || isPreviewingRoom) return
    if (walletBalance != null && walletBalance < buyIn) {
      setErrorMsg(`Insufficient balance. Need ${formatWalletAmount(buyIn, launch)} to buy in.`)
      setWalletOpen(true)
      return
    }
    creatingRef.current = true
    setIsCreatingRoom(true)
    setErrorMsg(null)
    void tryLockLandscape()
    soundEngine.unlock()
    const config = {
      variant: selectedVariant,
      smallBlind: tier.smallBlind,
      bigBlind: tier.bigBlind,
      maxPlayers: selectedPlayers,
      startingChips: buyIn,
    }
    setLastConfig(config)
    const host = (displayName || 'Player').trim().slice(0, 16) || 'Player'
    try {
      await ensureGuestSession()
      const table = await createPrivateRoom({
        name: `${host}'s ${activeTitle} Room`,
        variant: config.variant,
        smallBlind: config.smallBlind,
        bigBlind: config.bigBlind,
        maxPlayers: config.maxPlayers,
        startingChips: config.startingChips,
        privateRoom: true,
      })
      void refreshWallet()
      soundEngine.play('deal')
      enterTable(table.id)
    } catch (cause: unknown) {
      setErrorMsg(apiErrorMessage(cause))
      if (cause instanceof ApiRequestError && cause.code === 'INSUFFICIENT_BALANCE') {
        setWalletOpen(true)
        void refreshWallet()
      }
    } finally {
      creatingRef.current = false
      setIsCreatingRoom(false)
    }
  }

  const openJoinModal = () => {
    soundEngine.unlock()
    soundEngine.play('click')
    setErrorMsg(null)
    setJoinErrorMsg(null)
    setRoomPreview(null)
    setJoinOpen(true)
  }

  const closeJoinModal = () => {
    soundEngine.play('click')
    setJoinOpen(false)
    setJoinErrorMsg(null)
    setRoomPreview(null)
  }

  const handlePreviewRoom = async (overrideCode?: string) => {
    if (previewingRef.current || isMatchmaking || isCreatingRoom || isJoiningRoom) return
    const code = (overrideCode ?? joinCode).trim().toUpperCase().replace(/[^A-Z0-9]/g, '')
    if (code.length < 4) {
      setJoinErrorMsg('Enter a valid room code.')
      return
    }
    previewingRef.current = true
    setIsPreviewingRoom(true)
    setJoinErrorMsg(null)
    soundEngine.unlock()
    try {
      await ensureGuestSession()
      let preview: RoomPreview
      const expectedVariant = lockedVariant ?? undefined
      try {
        preview = await previewRoomByCode(code, expectedVariant)
      } catch (cause: unknown) {
        if (cause instanceof ApiRequestError && cause.status === 401 && !useAuthStore.getState().launch && !useAuthStore.getState().sessionBlocked) {
          useAuthStore.getState().logout()
          await ensureGuestSession()
          preview = await previewRoomByCode(code, expectedVariant)
        } else {
          throw cause
        }
      }
      setJoinCode(preview.roomCode)
      setRoomPreview(preview)
    } catch (cause: unknown) {
      setRoomPreview(null)
      setJoinErrorMsg(apiErrorMessage(cause))
    } finally {
      previewingRef.current = false
      setIsPreviewingRoom(false)
    }
  }

  const handleJoinRoom = async () => {
    if (joiningRef.current || isMatchmaking || isCreatingRoom || isPreviewingRoom) return
    if (!roomPreview) {
      await handlePreviewRoom()
      return
    }
    if (roomPreview.playerCount >= roomPreview.maxPlayers) {
      setJoinErrorMsg('This room is full.')
      return
    }
    if (walletBalance != null && walletBalance < roomPreview.startingChips) {
      setJoinErrorMsg(`Insufficient balance. Need ${formatWalletAmount(roomPreview.startingChips, launch)} to buy in.`)
      setWalletOpen(true)
      return
    }
    joiningRef.current = true
    setIsJoiningRoom(true)
    setJoinErrorMsg(null)
    void tryLockLandscape()
    soundEngine.unlock()
    try {
      await ensureGuestSession()
      let table
      const joinPayload = lockedVariant
        ? { code: roomPreview.roomCode, variant: lockedVariant }
        : { code: roomPreview.roomCode }
      try {
        table = await joinTableByCode(joinPayload)
      } catch (cause: unknown) {
        // Stale/missing token on 2nd laptop — mint a fresh guest and retry once.
        if (cause instanceof ApiRequestError && cause.status === 401 && !useAuthStore.getState().launch && !useAuthStore.getState().sessionBlocked) {
          useAuthStore.getState().logout()
          await ensureGuestSession()
          table = await joinTableByCode(joinPayload)
        } else {
          throw cause
        }
      }
      void refreshWallet()
      setJoinOpen(false)
      setJoinCode('')
      setRoomPreview(null)
      setJoinErrorMsg(null)
      soundEngine.play('deal')
      enterTable(table.id)
    } catch (cause: unknown) {
      setJoinErrorMsg(apiErrorMessage(cause))
      if (cause instanceof ApiRequestError && cause.code === 'INSUFFICIENT_BALANCE') {
        setWalletOpen(true)
        void refreshWallet()
      } else if (cause instanceof ApiRequestError && cause.code === 'GAME_ALREADY_STARTED') {
        void previewRoomByCode(roomPreview.roomCode)
          .then((latest) => setRoomPreview(latest))
          .catch(() => undefined)
      }
    } finally {
      joiningRef.current = false
      setIsJoiningRoom(false)
    }
  }

  const handleCancel = async () => {
    stopPolling()
    const ticketId = ticketRef.current
    ticketRef.current = null
    setIsMatchmaking(false)
    if (ticketId) {
      try {
        await cancelMatchmaking(ticketId)
      } catch {
        // the search UI is already closed; a late match is ignored
      }
    }
  }

  const selectVariant = (id: string) => {
    soundEngine.play('click')
    setSelectedVariant(id)
    setCurrentPage('CONFIGURE_TABLE')
  }

  const backToVariants = () => {
    if (variantLocked) return
    soundEngine.play('click')
    setCurrentPage('SELECT_VARIANT')
  }

  const changeTier = (next: number) => {
    soundEngine.play('click')
    setTierIndex(Math.max(0, Math.min(BLIND_TIERS.length - 1, next)))
  }

  const tierFill = `${(tierIndex / (BLIND_TIERS.length - 1)) * 100}%`
  const firstTier = BLIND_TIERS[0]
  const lastTier = BLIND_TIERS[BLIND_TIERS.length - 1]

  return (
    <LandscapeGate
      // Keep intro, game-selection, and table setup cleanly responsive in portrait & landscape.
      enabled={false}
    >
      <div
        className={`cr-shell ${
          currentPage === 'CONFIGURE_TABLE' || (currentPage === 'INTRO' && activeTheme)
            ? 'cr-setup-backdrop'
            : 'cr-backdrop'
        }${activeTheme ? ` cr-theme--${activeTheme}` : ''}`}
      >
        <header className="cr-topbar" style={{ display: currentPage === 'CONFIGURE_TABLE' ? 'none' : undefined }}>
          <div className="lobby-brand" title="Royal Poker">
            <RoyalPokerLogo />
          </div>

          <div className="cr-topbar-actions">
            <SoundToggle compact />
            <FullscreenToggle compact />

            <div className="cr-topbar-group">
              {isEditingName ? (
                <input
                  type="text"
                  value={localName}
                  onChange={(event) => setLocalName(event.target.value)}
                  onBlur={commitDisplayName}
                  onKeyDown={(event) => event.key === 'Enter' && commitDisplayName()}
                  autoFocus
                  maxLength={16}
                  aria-label="Your name"
                  className="cr-name-input"
                />
              ) : (
                <button
                  type="button"
                  className="cr-nav-btn"
                  disabled={Boolean(launch)}
                  onClick={() => {
                    soundEngine.play('click')
                    setIsEditingName(true)
                  }}
                >
                  {displayName || 'Player'}
                  {!launch && <Pencil size={12} strokeWidth={2} />}
                </button>
              )}

              <span className="cr-topbar-sep" aria-hidden />

              <Link
                to={variantLocked ? paths.history : currentPage === 'CONFIGURE_TABLE' ? paths.variantHistory(selectedVariant) : paths.history}
                className="cr-nav-btn"
                title="Game History"
                onClick={() => soundEngine.play('click')}
              >
                <History size={14} />
                <span>History</span>
              </Link>
            </div>

            {launch && (
              <button
                type="button"
                className="cr-nav-btn cr-nav-btn--boxed"
                onClick={() => exitOperatorGame(launch.closeUrl)}
              >
                <DoorOpen size={14} /> Exit
              </button>
            )}

            <button
              type="button"
              className="cr-wallet-pill"
              title="Open wallet"
              onClick={() => {
                soundEngine.play('click')
                setWalletOpen(true)
              }}
            >
              <Coins size={15} />
              <span>
                {walletBalance == null
                  ? 'Wallet'
                  : formatWalletAmount(walletBalance, launch)}
              </span>
            </button>
          </div>
        </header>

        <WalletModal
          isOpen={walletOpen}
          onClose={() => {
            setWalletOpen(false)
            void refreshWallet()
          }}
          onBalanceChange={setWalletBalance}
        />

        <main className={`cr-main${currentPage === 'CONFIGURE_TABLE' || currentPage === 'INTRO' ? ' cr-main--center' : ''}`}>
          {activeTable && !isMatchmaking && (
            <div className="cr-active-room-bar" role="status">
              <div className="cr-active-room-copy">
                <DoorOpen size={15} aria-hidden="true" />
                <span>
                  Active {activeTable.privateRoom && activeTable.roomCode ? `Room ${activeTable.roomCode}` : 'Table'} ·{' '}
                  <strong>{activeTable.name}</strong> ({activeTable.players.length}/{activeTable.maxPlayers})
                </span>
              </div>
              <button
                type="button"
                className="cr-active-room-btn"
                onClick={() => enterTable(activeTable.id)}
              >
                Return to Room →
              </button>
            </div>
          )}

          {currentPage === 'INTRO' && lockedArt && (
            <div className="cr-intro-stage">
              <div className="cr-intro">
                <h1 className="sr-only">{variantTitle(lockedArt.id)}</h1>
                <p className="cr-intro-tagline">{lockedArt.tagline}</p>
                <div className="cr-intro-preview">
                  <VariantBanner art={lockedArt} onSelect={() => selectVariant(lockedArt.id)} />
                </div>
                <button
                  type="button"
                  className="cr-btn-primary cr-intro-enter"
                  onClick={() => selectVariant(lockedArt.id)}
                >
                  <span>ENTER {lockedArt.title.toUpperCase()}</span>
                  <span aria-hidden>→</span>
                </button>
                <div className="cr-intro-links">
                  {showTournamentsInApp() && featureFlags.tournamentsEnabled && (
                    <Link className="cr-nav-btn cr-nav-btn--boxed" to={paths.tournaments}
                      onClick={() => soundEngine.play('click')}>
                      <Trophy size={15} aria-hidden="true" /> Tournaments
                    </Link>
                  )}
                </div>
              </div>
            </div>
          )}

          {currentPage === 'SELECT_VARIANT' && (
            <div className="cr-lobby">
              <h1 className="sr-only">
                {variantLocked && lockedVariant ? variantTitle(lockedVariant) : 'Choose Your Poker'}
              </h1>
              <div className="cr-hero-actions">
                {showTournamentsInApp() && featureFlags.tournamentsEnabled && (
                  <Link
                    className="cr-tournaments-btn"
                    to={paths.tournaments}
                    onClick={() => soundEngine.play('click')}
                  >
                    <Trophy size={17} aria-hidden="true" />
                    <span>Tournaments</span>
                  </Link>
                )}
                {featureFlags.createRoomEnabled && (
                  <button
                    type="button"
                    className="cr-join-lobby-btn"
                    onClick={openJoinModal}
                  >
                    <Link2 size={16} aria-hidden="true" />
                    <span>Join Room</span>
                  </button>
                )}
              </div>

              <div className={`cr-variants-grid${variantLocked ? ' cr-variants-grid--single' : ''}`}>
                {(variantLocked && lockedVariant
                  ? POKER_VARIANT_ART.filter((art) => art.id === lockedVariant)
                  : POKER_VARIANT_ART
                ).map((art) => (
                  <VariantBanner key={art.id} art={art} onSelect={() => selectVariant(art.id)} />
                ))}
              </div>
            </div>
          )}

          {currentPage === 'CONFIGURE_TABLE' && (
            <div className="cr-setup-shell">
              <div className="cr-setup-nav cr-setup-nav--desktop">
                {!variantLocked ? (
                  <button type="button" className="cr-setup-back" onClick={backToVariants}>
                    <ArrowLeft size={14} strokeWidth={2.5} />
                    <span>Change Game</span>
                  </button>
                ) : (
                  <div className="cr-setup-back" style={{ pointerEvents: 'none', opacity: 0.92 }}>
                    <Layers size={14} strokeWidth={2.2} />
                    <span>{variantTitle(selectedVariant)}</span>
                  </div>
                )}
                <StepProgressTracker />
                <StakeNavRight variant={selectedVariant} variantLocked={variantLocked} />
              </div>

              <div className="cr-setup-card">
                <span className="cr-corner-spade cr-corner-spade--bl" aria-hidden>♠</span>
                <span className="cr-corner-spade cr-corner-spade--br" aria-hidden>♠</span>

                <div className="cr-setup-nav cr-setup-nav--mobile">
                  {!variantLocked ? (
                    <button type="button" className="cr-setup-back" onClick={backToVariants}>
                      <ArrowLeft size={14} strokeWidth={2.5} />
                      <span>Change Game</span>
                    </button>
                  ) : (
                    <div className="cr-setup-back" style={{ pointerEvents: 'none', opacity: 0.92 }}>
                      <Layers size={14} strokeWidth={2.2} />
                      <span>{variantTitle(selectedVariant)}</span>
                    </div>
                  )}
                  <StepProgressTracker />
                  <StakeNavRight variant={selectedVariant} variantLocked={variantLocked} />
                </div>

                <div className="cr-setup-header">
                  <SetupHeaderCrest theme={activeArt.theme} />
                  <div className="cr-setup-ribbon">
                    <h2>{activeTitle.toUpperCase()}</h2>
                    <p>PLAY WITH SKILL</p>
                  </div>
                </div>

                <div className="cr-players-bar">
                  <div className="cr-players-label">
                    <UsersRound size={16} color="#f5e6bf" />
                    <span>Select Players</span>
                  </div>
                  <button
                    type="button"
                    className={`cr-seat-btn${selectedPlayers === 2 ? ' on' : ''}`}
                    onClick={() => {
                      soundEngine.play('click')
                      setSelectedPlayers(2)
                    }}
                  >
                    <Users size={15} />
                    <span>2 Players</span>
                    {selectedPlayers === 2 && (
                      <span className="cr-seat-check" aria-hidden>
                        <Check size={10} strokeWidth={3.2} />
                      </span>
                    )}
                  </button>
                  <button
                    type="button"
                    className={`cr-seat-btn${selectedPlayers === 6 ? ' on' : ''}`}
                    onClick={() => {
                      soundEngine.play('click')
                      setSelectedPlayers(6)
                    }}
                  >
                    <UsersRound size={15} />
                    <span>6 Players</span>
                    {selectedPlayers === 6 && (
                      <span className="cr-seat-check" aria-hidden>
                        <Check size={10} strokeWidth={3.2} />
                      </span>
                    )}
                  </button>
                </div>

                <div className="cr-stakes-panel">
                  <div className="cr-stakes-cols">
                    <div className="cr-stake-row">
                      <div className="cr-stake-info">
                        <Coins size={20} color="#ecc04d" style={{ flexShrink: 0 }} />
                        <div className="cr-stake-info-text">
                          <strong>Blinds</strong>
                          <span>Small / Big blind</span>
                        </div>
                      </div>
                      <StakeStepper
                        label="blinds"
                        value={`${formatChipCount(tier.smallBlind)}/${formatChipCount(tier.bigBlind)}`}
                        minusDisabled={tierIndex <= 0}
                        plusDisabled={tierIndex >= BLIND_TIERS.length - 1}
                        onMinus={() => changeTier(tierIndex - 1)}
                        onPlus={() => changeTier(tierIndex + 1)}
                      />
                    </div>

                    <div className="cr-stake-row">
                      <div className="cr-stake-info">
                        <Coins size={20} color="#ecc04d" style={{ flexShrink: 0 }} />
                        <div className="cr-stake-info-text">
                          <strong>Buy-in</strong>
                          <span>Chips to sit</span>
                        </div>
                      </div>
                      <StakeStepper
                        label="buy-in"
                        value={`🪙 ${formatChipCount(buyIn)}`}
                        minusDisabled={tierIndex <= 0}
                        plusDisabled={tierIndex >= BLIND_TIERS.length - 1}
                        onMinus={() => changeTier(tierIndex - 1)}
                        onPlus={() => changeTier(tierIndex + 1)}
                      />
                    </div>
                  </div>

                  <div className="cr-slider-block">
                    <input
                      type="range"
                      min={0}
                      max={BLIND_TIERS.length - 1}
                      step={1}
                      value={tierIndex}
                      aria-label="Table stakes"
                      onChange={(event) => changeTier(Number.parseInt(event.target.value, 10))}
                      className="cr-slider"
                      style={{ '--fill': tierFill } as CSSProperties}
                    />
                    <div className="cr-slider-bounds">
                      <span>
                        {firstTier.smallBlind}/{firstTier.bigBlind} ({formatChipCount(buyInFor(0))} Buy-in)
                      </span>
                      <span>
                        {formatChipCount(lastTier.smallBlind)}/{formatChipCount(lastTier.bigBlind)} (
                        {formatChipCount(buyInFor(BLIND_TIERS.length - 1))} Buy-in)
                      </span>
                    </div>
                  </div>
                </div>

                <div className="cr-pot-pill">
                  🏆 Table pot: up to <strong>🪙 {formatChipCount(buyIn * selectedPlayers)}</strong> ({Math.round(buyIn / tier.bigBlind)} big blinds each)
                </div>

                {errorMsg && <div className="cr-error" role="alert">{errorMsg}</div>}

                <div className="cr-actions">
                  <div className="cr-play-stage">
                    <LaurelSprig side="left" />
                    <button
                      type="button"
                      className="cr-btn-play"
                      onClick={() => {
                        soundEngine.unlock()
                        soundEngine.playOldClick()
                        handlePlay()
                      }}
                      disabled={isMatchmaking || isCreatingRoom || isJoiningRoom}
                    >
                      <Play size={16} fill="#191103" />
                      {isMatchmaking ? 'FINDING…' : 'PLAY NOW'}
                    </button>
                    <LaurelSprig side="right" />
                  </div>

                  {featureFlags.createRoomEnabled && (
                    <div className="cr-actions-sub">
                      <button
                        type="button"
                        className="cr-btn-emerald"
                        onClick={() => {
                          soundEngine.unlock()
                          soundEngine.play('click')
                          void handleCreateRoom()
                        }}
                        disabled={isMatchmaking || isCreatingRoom || isJoiningRoom || isPreviewingRoom}
                      >
                        <DoorOpen size={15} />
                        {isCreatingRoom ? 'CREATING…' : 'CREATE ROOM'}
                      </button>
                      <button
                        type="button"
                        className="cr-btn-emerald"
                        onClick={openJoinModal}
                        disabled={isMatchmaking || isCreatingRoom || isJoiningRoom || isPreviewingRoom}
                      >
                        <Link2 size={15} />
                        JOIN ROOM
                      </button>
                    </div>
                  )}
                </div>

                <div className="cr-footnote">
                  Blinds {formatChipCount(tier.smallBlind)}/{formatChipCount(tier.bigBlind)} &nbsp;•&nbsp; {selectedPlayers} Players Table &nbsp;•&nbsp; Buy-in <strong>🪙 {formatChipCount(buyIn)}</strong>
                </div>
              </div>
            </div>
          )}

          {(currentPage === 'SELECT_VARIANT' || currentPage === 'INTRO') && !isMatchmaking && (
            <button
              type="button"
              className="cr-avatar-fab"
              onClick={() => {
                soundEngine.play('click')
                setCharacterOpen(true)
              }}
              title="Choose character"
              aria-label="Choose character"
            >
              <img src={photoForCharacter(avatarId)} alt="Character" draggable={false} />
              <span>Choose character</span>
            </button>
          )}
        </main>

        {joinOpen && (
          <div className="cr-overlay" role="dialog" aria-label="Join room">
            <div className="cr-modal">
              <div className="cr-modal-head">
                <div>
                  <h2>JOIN ROOM</h2>
                  <p>{roomPreview ? 'CONFIRM ROOM & BUY-IN' : 'ENTER THE HOST\u0027S CODE'}</p>
                </div>
                <button
                  type="button"
                  className="cr-icon-close"
                  aria-label="Close"
                  onClick={closeJoinModal}
                >
                  <X size={16} />
                </button>
              </div>

              {!roomPreview ? (
                <>
                  <label className="cr-code-label" htmlFor="join-room-code">
                    Room code
                  </label>
                  <input
                    id="join-room-code"
                    className="cr-code-input"
                    value={joinCode}
                    autoFocus
                    autoComplete="off"
                    spellCheck={false}
                    maxLength={12}
                    placeholder="ABC123"
                    onChange={(event) => {
                      setJoinCode(event.target.value.toUpperCase())
                      setJoinErrorMsg(null)
                    }}
                    onKeyDown={(event) => {
                      if (event.key === 'Enter') void handlePreviewRoom()
                    }}
                  />
                  {joinErrorMsg && (
                    <div className="cr-error" role="alert">
                      {joinErrorMsg}
                    </div>
                  )}
                  <button
                    type="button"
                    className="cr-btn-primary"
                    style={{ width: '100%' }}
                    disabled={isPreviewingRoom || joinCode.trim().length < 4}
                    onClick={() => {
                      soundEngine.play('click')
                      void handlePreviewRoom()
                    }}
                  >
                    <KeyRound size={16} />
                    {isPreviewingRoom ? 'CHECKING CODE…' : 'FIND ROOM'}
                  </button>
                </>
              ) : (
                <>
                  <section className="cr-room-preview" aria-label="Room preview">
                    <div className="cr-room-preview__head">
                      <strong>{roomPreview.name}</strong>
                      <span className="cr-room-preview__variant">{variantTitle(roomPreview.variant)}</span>
                    </div>
                    <div className="cr-room-preview__grid">
                      <div className="cr-room-preview__cell">
                        <span>Blinds</span>
                        <strong>
                          {formatChipCount(roomPreview.smallBlind)}/{formatChipCount(roomPreview.bigBlind)}
                        </strong>
                      </div>
                      <div className="cr-room-preview__cell">
                        <span>Buy-in</span>
                        <strong>🪙 {formatChipCount(roomPreview.startingChips)}</strong>
                      </div>
                      <div className="cr-room-preview__cell">
                        <span>Seats</span>
                        <strong>
                          {roomPreview.playerCount}/{roomPreview.maxPlayers}
                        </strong>
                      </div>
                    </div>
                    {roomPreview.playerCount >= roomPreview.maxPlayers && (
                      <p className="cr-room-preview__note">This room is currently full.</p>
                    )}
                    {roomPreview.handInProgress && roomPreview.playerCount < roomPreview.maxPlayers && (
                      <p className="cr-room-preview__note">
                        Hand in progress — wait a few seconds and click Refresh to join before the next deal.
                      </p>
                    )}
                    {walletBalance != null && walletBalance < roomPreview.startingChips && (
                      <p className="cr-room-preview__note">
                        Insufficient wallet balance (need {formatWalletAmount(roomPreview.startingChips, launch)}).
                      </p>
                    )}
                  </section>

                  {joinErrorMsg && (
                    <div className="cr-error" role="alert">
                      {joinErrorMsg}
                    </div>
                  )}

                  {walletBalance != null && walletBalance < roomPreview.startingChips ? (
                    <button
                      type="button"
                      className="cr-btn-primary"
                      style={{ width: '100%' }}
                      onClick={() => {
                        soundEngine.play('click')
                        setWalletOpen(true)
                      }}
                    >
                      <Coins size={16} />
                      OPEN WALLET TO BUY IN
                    </button>
                  ) : (
                    <button
                      type="button"
                      className="cr-btn-primary"
                      style={{ width: '100%' }}
                      disabled={
                        isJoiningRoom
                        || roomPreview.playerCount >= roomPreview.maxPlayers
                        || roomPreview.handInProgress
                      }
                      onClick={() => {
                        soundEngine.play('click')
                        void handleJoinRoom()
                      }}
                    >
                      <KeyRound size={16} />
                      {isJoiningRoom
                        ? 'JOINING…'
                        : `BUY IN 🪙${formatChipCount(roomPreview.startingChips)} & JOIN`}
                    </button>
                  )}

                  <div className="cr-room-preview__subactions">
                    <button
                      type="button"
                      className="cr-btn-emerald"
                      disabled={isPreviewingRoom || isJoiningRoom}
                      onClick={() => {
                        soundEngine.play('click')
                        void handlePreviewRoom(roomPreview.roomCode)
                      }}
                    >
                      <RotateCw size={14} />
                      {isPreviewingRoom ? 'REFRESHING…' : 'REFRESH'}
                    </button>
                    <button
                      type="button"
                      className="cr-btn-emerald"
                      disabled={isPreviewingRoom || isJoiningRoom}
                      onClick={() => {
                        soundEngine.play('click')
                        setRoomPreview(null)
                        setJoinErrorMsg(null)
                      }}
                    >
                      CHANGE CODE
                    </button>
                  </div>
                </>
              )}
            </div>
          </div>
        )}

        {isMatchmaking && (
          <div className="cr-overlay" role="dialog" aria-label="Finding table">
            <div
              style={{
                position: 'absolute',
                top: '16px',
                right: '20px',
                display: 'flex',
                alignItems: 'center',
                gap: '8px',
                zIndex: 30,
              }}
            >
              <SoundToggle compact />
              <FullscreenToggle compact />
            </div>
            <div className="cr-modal cr-mm-modal">
              {rematchNotice && <div className="mm-rematch-note">Rematch started — same table settings</div>}

              <div className="cr-setup-head">
                <div>
                  <h2>FINDING TABLE</h2>
                  <p className="cr-setup-sub">
                    {activeTitle.toUpperCase()} · {selectedPlayers} PLAYERS
                  </p>
                </div>
                <span className="cr-setup-badge cr-mm-live-badge">
                  <i className="cr-mm-live-dot" aria-hidden />
                  LIVE · {Math.floor(mmQueueTime / 60)}:{String(mmQueueTime % 60).padStart(2, '0')}
                </span>
              </div>

              <div className="cr-mm-felt-stage">
                <div className="cr-mm-radar-wrap" aria-hidden>
                  <div className="cr-search-ring">
                    <span className="cr-search-track" />
                    <span className="cr-search-arc" />
                    <span className="cr-search-core">
                      <svg viewBox="0 0 24 24" width="20" height="20" fill="none" aria-hidden="true">
                        <path
                          d="M12 3C9.6 6.2 5.5 9.1 5.5 13.1c0 2.3 1.7 4 3.8 4 1.1 0 2-.5 2.7-1.2-.2 1.6-.8 3-2 4.1h4c-1.2-1.1-1.8-2.5-2-4.1.7.7 1.6 1.2 2.7 1.2 2.1 0 3.8-1.7 3.8-4C18.5 9.1 14.4 6.2 12 3Z"
                          fill="url(#mm-spade-gold)"
                          stroke="#fef08a"
                          strokeWidth="0.8"
                          strokeLinejoin="round"
                        />
                        <defs>
                          <linearGradient id="mm-spade-gold" x1="6" y1="3" x2="18" y2="20" gradientUnits="userSpaceOnUse">
                            <stop offset="0%" stopColor="#fef08a" />
                            <stop offset="55%" stopColor="#eab308" />
                            <stop offset="100%" stopColor="#b45309" />
                          </linearGradient>
                        </defs>
                      </svg>
                    </span>
                  </div>
                </div>

                <div className={`cr-mm-seats${selectedPlayers > 2 ? ' is-grid' : ''}`}>
                  <div className="cr-mm-seat is-you">
                    <img className="cr-mm-seat-avatar" src={photoForCharacter(avatarId)} alt="" draggable={false} />
                    <div className="cr-mm-seat-meta">
                      <strong>{displayName || 'You'}</strong>
                      <span>Seated · Ready</span>
                    </div>
                  </div>
                  {Array.from({ length: selectedPlayers - 1 }, (_, idx) => (
                    <div key={idx} className="cr-mm-seat is-searching">
                      <span className="cr-mm-seat-placeholder" aria-hidden>
                        <Users size={14} />
                      </span>
                      <div className="cr-mm-seat-meta">
                        <strong>Seat {idx + 2}</strong>
                        <span>{mmQueueTime < 3 ? 'Finding player…' : 'Preparing seat…'}</span>
                      </div>
                    </div>
                  ))}
                </div>
              </div>

              <div className="mm-status">
                {mmQueueTime < 3 ? 'Matching live players at your stakes' : 'Seating table & preparing deal'}
                <span className="mm-dots">
                  <i />
                  <i />
                  <i />
                </span>
              </div>

              <div className="cr-mm-specs">
                <div className="cr-mm-spec">
                  <span>Blinds</span>
                  <strong>{formatChipCount(tier.smallBlind)}/{formatChipCount(tier.bigBlind)}</strong>
                </div>
                <div className="cr-mm-spec">
                  <span>Buy-in</span>
                  <strong>🪙 {formatChipCount(buyIn)}</strong>
                </div>
                <div className="cr-mm-spec">
                  <span>Format</span>
                  <strong>{selectedPlayers}P Cash</strong>
                </div>
              </div>

              <button type="button" className="cr-cancel-btn" onClick={() => void handleCancel()}>
                <X size={16} strokeWidth={2.5} />
                Cancel Search
              </button>
            </div>
          </div>
        )}

        {characterOpen && (
          <div className="cr-overlay" onClick={() => setCharacterOpen(false)}>
            <div
              className="cr-avatar-dialog"
              role="dialog"
              aria-label="Choose character"
              onClick={(event) => event.stopPropagation()}
            >
              <div className="cr-modal-head">
                <h2>Choose character</h2>
                <button
                  type="button"
                  className="cr-icon-close"
                  onClick={() => setCharacterOpen(false)}
                  aria-label="Close"
                >
                  <X size={16} />
                </button>
              </div>
              <section className="cr-avatar-group">
                <h3>VIP Players</h3>
                <div className="cr-avatar-grid">
                  {PLAYER_CHARACTERS.map((character) => (
                    <button
                      key={character.id}
                      type="button"
                      className={`cr-avatar-cell${character.id === avatarId ? ' on' : ''}`}
                      aria-label={character.id}
                      aria-pressed={character.id === avatarId}
                      onClick={() => {
                        soundEngine.play('select')
                        setAvatarId(character.id)
                        setCharacterOpen(false)
                      }}
                    >
                      <img src={character.photo} alt="" draggable={false} />
                    </button>
                  ))}
                </div>
              </section>
            </div>
          </div>
        )}
      </div>
    </LandscapeGate>
  )
}
