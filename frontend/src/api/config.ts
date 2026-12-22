import { apiRequest } from './http'

export interface PlatformFeatureFlags {
  tournamentsEnabled: boolean
  createRoomEnabled: boolean
}

const DEFAULT_FLAGS: PlatformFeatureFlags = {
  tournamentsEnabled: true,
  createRoomEnabled: true,
}

export async function fetchPlatformFeatureFlags(): Promise<PlatformFeatureFlags> {
  try {
    const res = await apiRequest<Partial<PlatformFeatureFlags>>('/api/config/features')
    return {
      tournamentsEnabled: res.tournamentsEnabled !== false,
      createRoomEnabled: res.createRoomEnabled !== false,
    }
  } catch {
    return DEFAULT_FLAGS
  }
}
