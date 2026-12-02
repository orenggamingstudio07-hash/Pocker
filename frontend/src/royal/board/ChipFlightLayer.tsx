import { useEffect, useRef, useState, type CSSProperties } from 'react'
import { CHIP_TIERS, ClayChipSvg } from '@/royal/board/PokerChipStack'
import type { TableState } from '@/types/game'

type FlyingChip = {
  key: string
  x: number
  y: number
  dx: number
  dy: number
  rotStart: number
  rotEnd: number
  delayMs: number
  durationMs: number
  paletteIdx: number
}

type ChipFlightLayerProps = {
  state: TableState | null
  viewerId?: string
  bigBlind: number
}

const BET_FLIGHT_MS = 520
const SWEEP_FLIGHT_MS = 600
const WIN_FLIGHT_MS = 720

function stageRotation(): number {
  const root = document.getElementById('root')
  if (root) {
    const transform = window.getComputedStyle(root).transform
    if (transform && transform !== 'none') {
      const matrix = new DOMMatrix(transform)
      return (Math.round(Math.atan2(matrix.b, matrix.a) * (180 / Math.PI)) + 360) % 360
    }
  }
  return 0
}

function measurePoint(stage: HTMLElement, selector: string): { x: number; y: number } | null {
  const element = stage.querySelector(selector)
  if (!element) return null
  const stageRect = stage.getBoundingClientRect()
  const rect = element.getBoundingClientRect()
  const sx = rect.left + rect.width / 2
  const sy = rect.top + rect.height / 2
  const rotation = stageRotation()
  if (rotation === 0) {
    return { x: sx - stageRect.left, y: sy - stageRect.top }
  }
  const dx = sx - (stageRect.left + stageRect.width / 2)
  const dy = sy - (stageRect.top + stageRect.height / 2)
  const rad = (rotation * Math.PI) / 180
  return {
    x: stage.offsetWidth / 2 + dx * Math.cos(rad) + dy * Math.sin(rad),
    y: stage.offsetHeight / 2 - dx * Math.sin(rad) + dy * Math.cos(rad),
  }
}

function paletteForAmount(amount: number, bigBlind: number, offset: number): number {
  const bb = Math.max(1, bigBlind)
  const ratio = amount / bb
  const base = ratio <= 2 ? 0 : ratio <= 8 ? 1 : ratio <= 25 ? 2 : 4
  return (base + offset) % CHIP_TIERS.length
}

/** GPU-accelerated chip flight animations: player -> bet spot -> center pot -> winner. */
export function ChipFlightLayer({ state, viewerId, bigBlind }: ChipFlightLayerProps) {
  const layerRef = useRef<HTMLDivElement>(null)
  const prevStateRef = useRef<TableState | null>(null)
  const seqRef = useRef(0)
  const [flights, setFlights] = useState<FlyingChip[]>([])

  useEffect(() => {
    const prev = prevStateRef.current
    prevStateRef.current = state
    if (!state || !prev || prev.tableId !== state.tableId) return

    const stage = layerRef.current?.closest('.casino-table-stage') as HTMLElement | null
    if (!stage) return

    const spawned: FlyingChip[] = []
    const potPoint = measurePoint(stage, '#table-pot-target')

    const seatOriginFor = (playerId: string) =>
      playerId === viewerId
        ? (measurePoint(stage, '#hero-chip-origin') ?? measurePoint(stage, '#seat-self'))
        : measurePoint(stage, `#seat-${playerId}`)

    const betTargetFor = (playerId: string) =>
      playerId === viewerId
        ? (measurePoint(stage, '#bet-hero') ?? potPoint ?? seatOriginFor(playerId))
        : (measurePoint(stage, `#bet-${playerId}`) ?? potPoint ?? seatOriginFor(playerId))

    const sameHand = prev.handNumber === state.handNumber && state.handNumber > 0

    if (sameHand) {
      // 1. Player increased betThisRound -> fly chips from seat stack to bet spot on felt.
      for (const p of state.players) {
        const oldP = prev.players.find((row) => row.playerId === p.playerId)
        const prevBet = oldP?.betThisRound ?? 0
        const delta = p.betThisRound - prevBet
        if (delta > 0) {
          const from = seatOriginFor(p.playerId)
          const to = betTargetFor(p.playerId)
          if (from && to) {
            const count = Math.min(5, Math.max(2, Math.ceil(delta / Math.max(1, bigBlind))))
            for (let i = 0; i < count; i++) {
              seqRef.current += 1
              spawned.push({
                key: `bet-${seqRef.current}`,
                x: from.x + (i % 2 === 0 ? -4 : 4),
                y: from.y - i * 2.5,
                dx: to.x - from.x + (i - count / 2) * 1.5,
                dy: to.y - from.y - i * 2.5,
                rotStart: (i % 2 === 0 ? -16 : 14),
                rotEnd: (i % 2 === 0 ? 8 : -10),
                delayMs: i * 48,
                durationMs: BET_FLIGHT_MS,
                paletteIdx: paletteForAmount(delta, bigBlind, i),
              })
            }
          }
        }
      }

      // 2. Betting round swept to center pot (bets dropped to 0 while pot grew).
      const prevBetsTotal = prev.players.reduce((s, p) => s + p.betThisRound, 0)
      const currBetsTotal = state.players.reduce((s, p) => s + p.betThisRound, 0)
      if (prevBetsTotal > 0 && currBetsTotal === 0 && state.pot >= prev.pot && potPoint) {
        for (const oldP of prev.players) {
          if (oldP.betThisRound <= 0) continue
          const from = seatOriginFor(oldP.playerId)
          if (!from) continue
          const count = 4
          for (let i = 0; i < count; i++) {
            seqRef.current += 1
            const startX = from.x + (potPoint.x - from.x) * 0.28
            const startY = from.y + (potPoint.y - from.y) * 0.28
            spawned.push({
              key: `sweep-${seqRef.current}`,
              x: startX + (i % 2 === 0 ? -3 : 3),
              y: startY - i * 2,
              dx: potPoint.x - startX + (i - 1.5) * 2,
              dy: potPoint.y - startY - i * 2,
              rotStart: -14,
              rotEnd: 12,
              delayMs: i * 45,
              durationMs: SWEEP_FLIGHT_MS,
              paletteIdx: paletteForAmount(oldP.betThisRound, bigBlind, i),
            })
          }
        }
      }

      // 3. Hand completed -> fly chips from center pot to winner(s).
      if (prev.payouts.length === 0 && state.payouts.length > 0 && potPoint) {
        for (const payout of state.payouts) {
          const to = seatOriginFor(payout.playerId)
          if (!to) continue
          const count = 6
          for (let i = 0; i < count; i++) {
            seqRef.current += 1
            spawned.push({
              key: `win-${seqRef.current}`,
              x: potPoint.x + (i % 2 === 0 ? -5 : 5),
              y: potPoint.y - i * 2.5,
              dx: to.x - potPoint.x + (i - 2.5) * 2,
              dy: to.y - potPoint.y - i * 2,
              rotStart: 12,
              rotEnd: -10,
              delayMs: 140 + i * 55,
              durationMs: WIN_FLIGHT_MS,
              paletteIdx: paletteForAmount(payout.amount, bigBlind, i),
            })
          }
        }
      }
    }

    if (spawned.length === 0) return

    setFlights((curr) => [...curr, ...spawned])
    const maxEnd = Math.max(...spawned.map((c) => c.delayMs + c.durationMs))
    const timer = window.setTimeout(() => {
      const keys = new Set(spawned.map((c) => c.key))
      setFlights((curr) => curr.filter((c) => !keys.has(c.key)))
    }, maxEnd + 80)

    return () => window.clearTimeout(timer)
  }, [state, viewerId, bigBlind])

  return (
    <div ref={layerRef} className="chip-flight-layer" aria-hidden>
      {flights.map((chip) => (
        <div
          key={chip.key}
          className="chip-flight-item"
          style={
            {
              left: `${chip.x}px`,
              top: `${chip.y}px`,
              '--chip-dx': `${chip.dx}px`,
              '--chip-dy': `${chip.dy}px`,
              '--chip-rot-start': `${chip.rotStart}deg`,
              '--chip-rot-end': `${chip.rotEnd}deg`,
              animationDelay: `${chip.delayMs}ms`,
              animationDuration: `${chip.durationMs}ms`,
            } as CSSProperties
          }
        >
          <ClayChipSvg palette={CHIP_TIERS[chip.paletteIdx]} />
        </div>
      ))}
    </div>
  )
}
