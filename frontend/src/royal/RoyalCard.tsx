import { parseCard } from '@/utils/cards'

type RoyalCardProps = {
  code: string
  size?: 'normal' | 'small' | 'large'
  selected?: boolean
  className?: string
  onClick?: () => void
  label?: string
}

type PipPoint = readonly [x: number, y: number, flip?: boolean]

const PIP_LAYOUT: Record<string, readonly PipPoint[]> = {
  '2': [
    [50, 16],
    [50, 84, true],
  ],
  '3': [
    [50, 16],
    [50, 50],
    [50, 84, true],
  ],
  '4': [
    [28, 16],
    [72, 16],
    [28, 84, true],
    [72, 84, true],
  ],
  '5': [
    [28, 16],
    [72, 16],
    [50, 50],
    [28, 84, true],
    [72, 84, true],
  ],
  '6': [
    [28, 16],
    [72, 16],
    [28, 50],
    [72, 50],
    [28, 84, true],
    [72, 84, true],
  ],
  '7': [
    [28, 16],
    [72, 16],
    [50, 33],
    [28, 50],
    [72, 50],
    [28, 84, true],
    [72, 84, true],
  ],
  '8': [
    [28, 16],
    [72, 16],
    [50, 33],
    [28, 50],
    [72, 50],
    [50, 67, true],
    [28, 84, true],
    [72, 84, true],
  ],
  '9': [
    [28, 14],
    [72, 14],
    [28, 38],
    [72, 38],
    [50, 50],
    [28, 62, true],
    [72, 62, true],
    [28, 86, true],
    [72, 86, true],
  ],
  T: [
    [28, 14],
    [72, 14],
    [50, 26],
    [28, 38],
    [72, 38],
    [28, 62, true],
    [72, 62, true],
    [50, 74, true],
    [28, 86, true],
    [72, 86, true],
  ],
}

const SUIT_PATHS: Record<string, string> = {
  S: 'M50 5 C36 24 12 43 12 62 C12 76 24 84 36 84 C43 84 47 80 49 75 C47 83 44 89 39 94 L61 94 C56 89 53 83 51 75 C53 80 57 84 64 84 C76 84 88 76 88 62 C88 43 64 24 50 5 Z',
  H: 'M50 92 C50 92 10 64 10 35 C10 18 22 8 35 8 C43 8 48 13 50 19 C52 13 57 8 65 8 C78 8 90 18 90 35 C90 64 50 92 50 92 Z',
  D: 'M50 5 C60 28 73 41 90 50 C73 59 60 72 50 95 C40 72 27 59 10 50 C27 41 40 28 50 5 Z',
  C: 'M50 8 C38 8 30 16 30 27 C30 34 34 39 39 42 C30 40 14 44 12 59 C11 71 21 79 33 79 C40 79 46 75 49 70 C47 79 44 87 38 93 L62 93 C56 87 53 79 51 70 C54 75 60 79 67 79 C79 79 89 71 88 59 C86 44 70 40 61 42 C66 39 70 34 70 27 C70 16 62 8 50 8 Z',
}

function SuitVector({ suit, className = '' }: { suit: string; className?: string }) {
  const path = SUIT_PATHS[suit]
  if (!path) {
    return <span className={className} aria-hidden>★</span>
  }
  return (
    <svg className={`card-suit-svg ${className}`.trim()} viewBox="0 0 100 100" fill="currentColor" shapeRendering="geometricPrecision" aria-hidden>
      <path d={path} />
    </svg>
  )
}

const COURT_ARTWORK: Record<string, string> = {
  K: '/cards/court-king.jpg',
  Q: '/cards/court-queen.jpg',
  J: '/cards/court-jack.jpg',
}

function CourtArtwork({ rank, suit }: { rank: string; suit: string }) {
  const artwork = COURT_ARTWORK[rank]
  return (
    <span className="card-court-frame" aria-hidden>
      <span className="card-court-corner card-court-corner--tl">
        <SuitVector suit={suit} />
      </span>
      {artwork && (
        <img className="card-court-img" src={artwork} alt="" draggable={false} />
      )}
      <span className="card-court-corner card-court-corner--br">
        <SuitVector suit={suit} />
      </span>
    </span>
  )
}

function CardCenterArtwork({
  rank,
  suit,
  small,
}: {
  rank: string
  suit: string
  small: boolean
}) {
  if (small) {
    return (
      <span className="card-center-pip" aria-hidden>
        <SuitVector suit={suit} />
      </span>
    )
  }

  if (rank === 'K' || rank === 'Q' || rank === 'J') {
    return <CourtArtwork rank={rank} suit={suit} />
  }

  if (rank === 'A') {
    return (
      <span className={`card-ace-center${suit === 'S' ? ' card-ace-center--spade' : ''}`} aria-hidden>
        {suit === 'S' ? (
          <img className="card-ace-spade-img" src="/cards/ace-spades.jpg" alt="" draggable={false} />
        ) : (
          <span className="card-ace-pip">
            <SuitVector suit={suit} />
          </span>
        )}
      </span>
    )
  }

  const pips = PIP_LAYOUT[rank]
  if (pips) {
    return (
      <span className="card-pip-grid" aria-hidden>
        {pips.map(([x, y, flip], idx) => (
          <span
            key={idx}
            className={`card-pip-dot${flip ? ' is-flipped' : ''}`}
            style={{ left: `${x}%`, top: `${y}%` }}
          >
            <SuitVector suit={suit} />
          </span>
        ))}
      </span>
    )
  }

  return (
    <span className="card-center-pip" aria-hidden>
      <SuitVector suit={suit} />
    </span>
  )
}

/** Poker card code ("As", "Td") drawn with authentic linen-stock playing card faces. */
export function RoyalCard({ code, size = 'normal', selected = false, className = '', onClick, label }: RoyalCardProps) {
  const card = parseCard(code)
  const sizeClass = size !== 'normal' ? `rummy-card--${size}` : ''

  if (card.hidden) {
    return <div className={`rummy-card-back royal-card-back ${sizeClass} ${className}`} role="img" aria-label="Facedown card" />
  }

  const rank = card.rank === 'T' ? '10' : card.rank
  const marks = (
    <>
      <span className={`card-corner-rank${rank.length > 1 ? ' card-corner-rank--wide' : ''}`}>{rank}</span>
      <span className="card-corner-suit">
        <SuitVector suit={card.suit} />
      </span>
    </>
  )

  const classes = ['rummy-card', sizeClass, selected ? 'selected' : '', card.red ? 'is-red' : 'is-black', className]
    .filter(Boolean)
    .join(' ')

  if (onClick) {
    return (
      <button type="button" className={classes} onClick={onClick} aria-label={label ?? card.label} aria-pressed={selected}>
        <span className="card-corner card-corner--tl">{marks}</span>
        <CardCenterArtwork rank={card.rank} suit={card.suit} small={size === 'small'} />
        <span className="card-corner card-corner--br">{marks}</span>
      </button>
    )
  }

  return (
    <div className={classes} role="img" aria-label={label ?? card.label}>
      <div className="card-corner card-corner--tl">{marks}</div>
      <CardCenterArtwork rank={card.rank} suit={card.suit} small={size === 'small'} />
      <div className="card-corner card-corner--br">{marks}</div>
    </div>
  )
}
