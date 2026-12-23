const DEVICE_ID_KEY = 'poker.deviceId'

export function getDeviceId(): string {
  try {
    const existing = sessionStorage.getItem(DEVICE_ID_KEY)
    if (existing && existing.trim().length > 0) {
      return existing
    }
    const generated =
      typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
        ? crypto.randomUUID()
        : `dev-${Math.random().toString(36).slice(2)}-${Date.now().toString(36)}`
    sessionStorage.setItem(DEVICE_ID_KEY, generated)
    return generated
  } catch {
    return 'dev-fallback'
  }
}
