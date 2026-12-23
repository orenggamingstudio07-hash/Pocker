import { http } from '@/api/http'
import type { CreateTableRequest, JoinByCodeRequest, JoinTableRequest, RoomPreview, TableDetail, TableSummary } from '@/types/api'
import type { TableState } from '@/types/game'

export function listTables(): Promise<TableSummary[]> {
  return http<TableSummary[]>('/api/tables')
}

export function createTable(request: CreateTableRequest): Promise<TableDetail> {
  return http<TableDetail>('/api/tables', {
    method: 'POST',
    body: JSON.stringify(request),
  })
}

export function createPrivateRoom(request: CreateTableRequest): Promise<TableDetail> {
  return http<TableDetail>('/api/tables/private', {
    method: 'POST',
    body: JSON.stringify(request),
  })
}

export async function getActiveTable(): Promise<TableDetail | null> {
  return (await http<TableDetail | undefined>('/api/tables/active')) ?? null
}

export function previewRoomByCode(code: string, variant?: string): Promise<RoomPreview> {
  const query = variant ? `?variant=${encodeURIComponent(variant)}` : ''
  return http<RoomPreview>(`/api/tables/code/${encodeURIComponent(code)}${query}`)
}

export function getTable(tableId: string): Promise<TableDetail> {
  return http<TableDetail>(`/api/tables/${tableId}`)
}

export function joinTable(tableId: string, request: JoinTableRequest = {}): Promise<TableDetail> {
  return http<TableDetail>(`/api/tables/${tableId}/join`, {
    method: 'POST',
    body: JSON.stringify(request),
  })
}

export function joinTableByCode(request: JoinByCodeRequest): Promise<TableDetail> {
  return http<TableDetail>('/api/tables/join-by-code', {
    method: 'POST',
    body: JSON.stringify(request),
  })
}

export function leaveTable(tableId: string, keepalive = false): Promise<TableDetail> {
  return http<TableDetail>(`/api/tables/${tableId}/leave`, {
    method: 'POST',
    keepalive,
  })
}

export function startTable(tableId: string): Promise<TableState> {
  return http<TableState>(`/api/tables/${tableId}/start`, {
    method: 'POST',
  })
}

export function getTableState(tableId: string): Promise<TableState> {
  return http<TableState>(`/api/tables/${tableId}/state`)
}

export function claimTableDevice(tableId: string): Promise<void> {
  return http<void>(`/api/tables/${tableId}/device`, {
    method: 'POST',
  })
}

export function sitInTable(tableId: string): Promise<TableState> {
  return http<TableState>(`/api/tables/${tableId}/sit-in`, {
    method: 'POST',
  })
}

export function getTournamentGame(tableId: string): Promise<[TableDetail, TableState]> {
  const path = `/api/tournament-tables/${encodeURIComponent(tableId)}`
  return Promise.all([http<TableDetail>(path), http<TableState>(`${path}/state`)])
}
