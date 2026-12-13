// SPDX-FileCopyrightText: 2025-2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later

package com.valhalla.thor.domain.model

/** Android grants force-stop to root and the shell UID. */
fun canForceStopApps(state: PrivilegeState): Boolean = state.isReady && state.active.hasShellAccess
