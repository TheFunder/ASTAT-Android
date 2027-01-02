package com.remontyash.relay.vpn

/**
 * Legacy OS-registered Quick Settings tile component kept under `com.remontyash.relay.vpn`
 * so users upgrading from v6.3.1 retain their pinned ColorOS / Android QS tile.
 * This is the sole manifest entry carrying `android.service.quicksettings.action.QS_TILE`.
 */
class RelayTileService : app.astat.android.vpn.RelayTileService()
