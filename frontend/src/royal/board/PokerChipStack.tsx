import { formatChipCount } from '@/utils/cards'

export type ChipPalette = {
  side: string
  top: string
  stroke: string
  spot: string
  inlay: string
  inlayStroke: string
}

export const CHIP_TIERS: readonly ChipPalette[] = [
  {
    side: '#064e3b',
    top: '#10b981',
    stroke: '#022c22',
    spot: '#ecfdf5',
    inlay: '#065f46',
    inlayStroke: '#fde68a',
  },
  {
    side: '#7f1d1d',
    top: '#dc2626',
    stroke: '#450a0a',
    spot: '#fef2f2',
    inlay: '#991b1b',
    inlayStroke: '#fde68a',
  },
  {
    side: '#1e3a8a',
    top: '#2563eb',
    stroke: '#172554',
    spot: '#eff6ff',
    inlay: '#1d4ed8',
    inlayStroke: '#fde68a',
  },
  {
    side: '#92400e',
    top: '#f59e0b',
    stroke: '#451a03',
    spot: '#fffbeb',
    inlay: '#fffbeb',
    inlayStroke: '#b45309',
  },
  {
    side: '#18181b',
    top: '#27272a',
    stroke: '#09090b',
    spot: '#fde68a',
    inlay: '#18181b',
    inlayStroke: '#f59e0b',
  },
]

function ClayChip({
  cx,
  cy,
  palette,
}: {
  cx: number
  cy: number
  palette: ChipPalette
}) {
  return (
    <g>
      <ellipse cx={cx} cy={cy + 2.4} rx="9.5" ry="3.8" fill={palette.side} stroke={palette.stroke} strokeWidth="0.7" />
      <ellipse cx={cx} cy={cy} rx="9.5" ry="3.8" fill={palette.top} stroke={palette.stroke} strokeWidth="0.7" />
      <ellipse cx={cx} cy={cy} rx="8.8" ry="3.3" stroke={palette.spot} strokeWidth="1.05" strokeDasharray="2.5 2.8" />
      <ellipse cx={cx} cy={cy} rx="5.1" ry="1.9" fill={palette.inlay} stroke={palette.inlayStroke} strokeWidth="0.65" />
    </g>
  )
}

function chipCountFor(amount: number, bigBlind: number): number {
  if (amount <= 0) return 0
  const bb = Math.max(1, bigBlind)
  const ratio = amount / bb
  if (ratio <= 1.5) return 2
  if (ratio <= 5) return 3
  if (ratio <= 15) return 4
  return 5
}

function paletteIndexFor(amount: number, bigBlind: number, layer: number): number {
  const bb = Math.max(1, bigBlind)
  const ratio = amount / bb
  const base = ratio <= 2 ? 0 : ratio <= 8 ? 1 : ratio <= 25 ? 2 : 4
  return (base + layer) % CHIP_TIERS.length
}

export function ClayChipSvg({ palette }: { palette: ChipPalette }) {
  return (
    <svg viewBox="0 0 22 14" width="20" height="13" fill="none" shapeRendering="geometricPrecision" aria-hidden>
      <ClayChip cx={11} cy={6} palette={palette} />
    </svg>
  )
}

type PokerChipStackProps = {
  id?: string
  amount: number
  bigBlind?: number
  variant?: 'bet' | 'pot'
  showAmount?: boolean
  className?: string
}

/** Realistic clay casino poker chip stack for player bets and the center pot. */
export function PokerChipStack({
  id,
  amount,
  bigBlind = 20,
  variant = 'bet',
  showAmount = true,
  className = '',
}: PokerChipStackProps) {
  if (amount <= 0 && variant === 'bet') return null

  const bb = Math.max(1, bigBlind)
  const ratio = amount / bb
  const stacks = variant === 'pot' ? (amount <= 0 ? 1 : ratio <= 6 ? 1 : ratio <= 24 ? 2 : 3) : 1
  const chipsPerStack = variant === 'pot' ? (amount <= 0 ? 2 : Math.min(5, chipCountFor(amount, bb))) : chipCountFor(amount, bb)

  const svgWidth = stacks === 1 ? 24 : stacks === 2 ? 36 : 46
  const svgHeight = 26

  const stackPositions =
    stacks === 1
      ? [{ x: 12, count: chipsPerStack, baseLayer: 0 }]
      : stacks === 2
        ? [
            { x: 11, count: Math.max(2, chipsPerStack - 1), baseLayer: 0 },
            { x: 25, count: chipsPerStack, baseLayer: 2 },
          ]
        : [
            { x: 11, count: Math.max(2, chipsPerStack - 2), baseLayer: 0 },
            { x: 35, count: Math.max(2, chipsPerStack - 1), baseLayer: 1 },
            { x: 23, count: chipsPerStack, baseLayer: 3 },
          ]

  return (
    <div id={id} className={`poker-chip-bet poker-chip-bet--${variant} ${className}`.trim()} aria-label={showAmount ? `Bet ${amount}` : undefined}>
      <svg
        className="poker-chip-bet__svg"
        viewBox={`0 0 ${svgWidth} ${svgHeight}`}
        width={svgWidth}
        height={svgHeight}
        fill="none"
        shapeRendering="geometricPrecision"
        aria-hidden
      >
        {stackPositions.map((stack, sIdx) =>
          Array.from({ length: stack.count }, (_, idx) => {
            const cy = 20 - idx * 3.1
            const palette = CHIP_TIERS[paletteIndexFor(amount, bb, stack.baseLayer + idx)]
            return <ClayChip key={`${sIdx}-${idx}`} cx={stack.x} cy={cy} palette={palette} />
          }),
        )}
      </svg>
      {showAmount && <span className="poker-chip-bet__amount">{formatChipCount(amount)}</span>}
    </div>
  )
}
