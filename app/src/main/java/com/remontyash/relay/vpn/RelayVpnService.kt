package com.remontyash.relay.vpn

/**
 * Legacy OS-registered VpnService component kept under `com.remontyash.relay.vpn`
 * so Android Always-On VPN bindings from v6.3.1 continue to resolve across upgrade.
 */
class RelayVpnService : app.astat.android.vpn.RelayVpnService()
