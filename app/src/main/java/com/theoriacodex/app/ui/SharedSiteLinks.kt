package com.theoriacodex.app.ui

import com.theoriacodex.domain.links.TheoriaShareLink

internal fun TheoriaShell.openSharedSite(link: TheoriaShareLink.CustomSite) {
    container.customSites.requestSetup(link.address.baseUrl, probe = false)
    openSites()
}
