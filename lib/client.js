/**
 * dsh-phone-host — client half.
 *
 * Minimal probe so the web bundle loads without breaking the settings page.
 * The phone UI itself doesn't need a client module: the bridge serves the
 * regular DSH web app.
 */

window.__ModuleLoader__.load({
  id: 'dsh-phone-host',
  factory: (require) => {
    try {
      // eslint-disable-next-line no-console
      console.log('[dsh-phone-host] client half loaded')
      window.__DSH_PHONE_HOST_CLIENT__ = { loadedAt: Date.now() }
    } catch (error) {
      // eslint-disable-next-line no-console
      console.error('[dsh-phone-host] client probe failed', error)
    }
    return {
      // Cordis rejects a client plugin whose value exposes no `apply`; keep a no-op.
      apply() {},
    }
  },
})
