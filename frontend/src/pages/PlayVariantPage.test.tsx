import { createMemoryRouter, RouterProvider } from 'react-router-dom'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { getMatchmakingTicket, joinMatchmaking } from '@/api/matchmaking'
import { createPrivateRoom, joinTableByCode, previewRoomByCode } from '@/api/tables'
import { useProfileStore } from '@/royal/profileStore'
import { appRouteObjects } from '@/routes/appRouteObjects'
import { useAuthStore } from '@/store/authStore'

vi.mock('@/api/matchmaking', () => ({
  joinMatchmaking: vi.fn(),
  getMatchmakingTicket: vi.fn(),
  cancelMatchmaking: vi.fn(),
}))

vi.mock('@/api/tables', () => ({
  listTables: vi.fn().mockResolvedValue([]),
  createTable: vi.fn(),
  createPrivateRoom: vi.fn(),
  getActiveTable: vi.fn().mockResolvedValue(null),
  previewRoomByCode: vi.fn(),
  getTable: vi.fn().mockReturnValue(new Promise(() => {})),
  joinTable: vi.fn(),
  joinTableByCode: vi.fn(),
  leaveTable: vi.fn(),
  startTable: vi.fn(),
  getTableState: vi.fn().mockReturnValue(new Promise(() => {})),
}))

vi.mock('@/api/auth', async (importOriginal) => ({
  ...await importOriginal<typeof import('@/api/auth')>(),
  login: vi.fn(),
  register: vi.fn(),
  createGuestSession: vi.fn(),
  fetchCurrentUser: vi.fn(),
}))

vi.mock('@/services/gameSocket', () => ({
  gameSocket: {
    connect: vi.fn().mockResolvedValue(undefined),
    subscribeTable: vi.fn(),
    disconnect: vi.fn(),
    sendAction: vi.fn(),
    setOnReady: vi.fn(),
  },
}))

const matchMock = vi.mocked(joinMatchmaking)
const ticketMock = vi.mocked(getMatchmakingTicket)
const createPrivateMock = vi.mocked(createPrivateRoom)
const previewRoomMock = vi.mocked(previewRoomByCode)
const joinByCodeMock = vi.mocked(joinTableByCode)

function renderAt(path: string) {
  const router = createMemoryRouter(appRouteObjects, { initialEntries: [path] })
  render(<RouterProvider router={router} />)
  return router
}

describe('stake setup and matchmaking', () => {
  beforeEach(() => {
    localStorage.clear()
    useProfileStore.setState({
      displayName: 'Player',
      lastConfig: null,
      rematchPending: false,
    })
    matchMock.mockReset()
    ticketMock.mockReset()
    createPrivateMock.mockReset()
    previewRoomMock.mockReset()
    joinByCodeMock.mockReset()
    useAuthStore.setState({
      token: 'jwt-token',
      user: {
        id: '11111111-1111-1111-1111-111111111111',
        username: 'player1',
        email: 'player1@poker.local',
        createdAt: '2026-01-01T00:00:00Z',
      },
    })
  })

  it("configures a Hold'em table and opens the matched game", async () => {
    matchMock.mockResolvedValue({
      ticketId: 'ticket-1',
      status: 'MATCHED',
      matchedTableId: 'table-1',
      createdAt: '2026-01-01T00:00:00Z',
    })
    const router = renderAt('/play/TEXAS_HOLDEM')

    expect(await screen.findByRole('heading', { name: "TEXAS HOLD'EM" })).toBeInTheDocument()
    expect(screen.getByText('10/20')).toBeInTheDocument()
    expect(screen.getByText('1/2 (10 Buy-in)')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: '2 Players' }))
    await userEvent.click(screen.getByRole('button', { name: 'Raise blinds' }))
    expect(screen.getByText('25/50')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: /play now/i }))

    await waitFor(() => {
      expect(matchMock).toHaveBeenCalledWith({
        variant: 'TEXAS_HOLDEM',
        smallBlind: 25,
        bigBlind: 50,
        maxPlayers: 2,
        startingChips: 2500,
        allowBotFallback: true,
      })
      expect(router.state.location.pathname).toBe('/game/table-1')
    })
  })

  it('shows the finding-table search while queued and cancels back to setup', async () => {
    matchMock.mockResolvedValue({ ticketId: 'ticket-2', status: 'QUEUED', createdAt: '2026-01-01T00:00:00Z' })
    ticketMock.mockResolvedValue({ ticketId: 'ticket-2', status: 'QUEUED', createdAt: '2026-01-01T00:00:00Z' })
    renderAt('/play/OMAHA')

    await userEvent.click(await screen.findByRole('button', { name: /play now/i }))
    expect(await screen.findByRole('dialog', { name: 'Finding table' })).toBeInTheDocument()
    expect(screen.getByText('FINDING TABLE')).toBeInTheDocument()

    await userEvent.click(screen.getByRole('button', { name: /cancel search/i }))
    expect(screen.queryByRole('dialog', { name: 'Finding table' })).not.toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'OMAHA' })).toBeInTheDocument()
  })

  it('goes back from setup to the game picker', async () => {
    renderAt('/play/RAZZ')
    const [changeGame] = await screen.findAllByRole('button', { name: /change game/i })
    await userEvent.click(changeGame!)
    expect(await screen.findByRole('heading', { name: /choose your poker/i })).toBeInTheDocument()
  })

  it('creates a private room atomically and enters the room', async () => {
    createPrivateMock.mockResolvedValue({
      id: 'room-1',
      name: "player1's Hold'em Room",
      variant: 'TEXAS_HOLDEM',
      smallBlind: 10,
      bigBlind: 20,
      startingChips: 1000,
      maxPlayers: 6,
      status: 'WAITING',
      createdBy: '11111111-1111-1111-1111-111111111111',
      createdAt: '2026-01-01T00:00:00Z',
      players: [{ playerId: '11111111-1111-1111-1111-111111111111', username: 'player1', seat: 0, chipStack: 1000 }],
      privateRoom: true,
      roomCode: 'XYZ789',
    })
    const router = renderAt('/play/TEXAS_HOLDEM')

    await userEvent.click(await screen.findByRole('button', { name: /create room/i }))
    await waitFor(() => {
      expect(createPrivateMock).toHaveBeenCalledWith({
        name: "Player's Texas Hold'em Room",
        variant: 'TEXAS_HOLDEM',
        smallBlind: 10,
        bigBlind: 20,
        maxPlayers: 6,
        startingChips: 1000,
        privateRoom: true,
      })
      expect(router.state.location.pathname).toBe('/game/room-1')
    })
  })

  it('previews room details from the main lobby before buying in by code', async () => {
    previewRoomMock.mockResolvedValue({
      id: 'room-2',
      name: "Host's Omaha Room",
      variant: 'OMAHA',
      smallBlind: 25,
      bigBlind: 50,
      startingChips: 2500,
      maxPlayers: 6,
      playerCount: 1,
      status: 'WAITING',
      handInProgress: false,
      roomCode: 'K9M4PQ',
    })
    joinByCodeMock.mockResolvedValue({
      id: 'room-2',
      name: "Host's Omaha Room",
      variant: 'OMAHA',
      smallBlind: 25,
      bigBlind: 50,
      startingChips: 2500,
      maxPlayers: 6,
      status: 'WAITING',
      createdBy: '22222222-2222-2222-2222-222222222222',
      createdAt: '2026-01-01T00:00:00Z',
      players: [],
      privateRoom: true,
      roomCode: 'K9M4PQ',
    })
    const router = renderAt('/')

    await userEvent.click(await screen.findByRole('button', { name: /join room/i }))
    const codeInput = await screen.findByLabelText('Room code')
    await userEvent.type(codeInput, 'k9m4pq')
    await userEvent.click(screen.getByRole('button', { name: /find room/i }))

    expect(await screen.findByRole('region', { name: 'Room preview' })).toBeInTheDocument()
    expect(screen.getByText("Host's Omaha Room")).toBeInTheDocument()
    expect(screen.getByText('Omaha')).toBeInTheDocument()
    expect(joinByCodeMock).not.toHaveBeenCalled()

    await userEvent.click(screen.getByRole('button', { name: /buy in 🪙2,500 & join/i }))
    await waitFor(() => {
      expect(joinByCodeMock).toHaveBeenCalledWith({ code: 'K9M4PQ' })
      expect(router.state.location.pathname).toBe('/game/room-2')
    })
  })
})
