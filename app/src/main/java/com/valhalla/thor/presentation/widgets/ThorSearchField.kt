// SPDX-FileCopyrightText: 2026 Trinadh Thatakula <github.com/trinadhthatakula/Thor>
// SPDX-License-Identifier: GPL-3.0-or-later
package com.valhalla.thor.presentation.widgets

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.valhalla.thor.R

/** Input only: the host list already presents results and retains its own Back/keyboard behavior. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThorSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    clearTrigger: Int = 0,
    resetKey: Any? = Unit,
) {
    val input = remember { TextFieldState(query) }
    val reportQuery by rememberUpdatedState(onQueryChange)
    val pendingEchoes = remember { ArrayDeque<String>() }
    var lastReported by remember { mutableStateOf(query) }

    LaunchedEffect(resetKey) {
        pendingEchoes.clear()
        lastReported = query
        if (input.text.toString() != query) {
            input.setTextAndPlaceCursorAtEnd(query)
        }
    }

    LaunchedEffect(clearTrigger) {
        if (clearTrigger > 0) {
            pendingEchoes.clear()
            lastReported = ""
            if (input.text.isNotEmpty()) {
                input.edit { replace(0, length, "") }
            }
        }
    }

    LaunchedEffect(query) {
        val current = input.text.toString()
        if (query == current) {
            val idx = pendingEchoes.indexOf(query)
            if (idx >= 0) {
                repeat(idx + 1) { pendingEchoes.removeFirst() }
            }
        } else {
            val idx = pendingEchoes.indexOf(query)
            if (idx >= 0) {
                // Ignore stale echoes from asynchronous ViewModel filtering while user input is ahead.
                repeat(idx + 1) { pendingEchoes.removeFirst() }
            } else {
                pendingEchoes.clear()
                lastReported = query
                input.setTextAndPlaceCursorAtEnd(query)
            }
        }
    }

    LaunchedEffect(input) {
        snapshotFlow { input.text.toString() }.collect { text ->
            if (text != lastReported) {
                lastReported = text
                if (pendingEchoes.size >= 64) pendingEchoes.removeFirst()
                pendingEchoes.addLast(text)
                reportQuery(text)
            }
        }
    }

    SearchBarDefaults.InputField(
        textFieldState = input,
        searchBarState = rememberSearchBarState(),
        onSearch = { onSearch() },
        modifier = modifier,
        placeholder = { Text(placeholder) },
        leadingIcon = { Icon(painterResource(R.drawable.round_search), contentDescription = null) },
        trailingIcon = {
            if (input.text.isNotEmpty()) IconButton(onClick = { input.edit { replace(0, length, "") } }) {
                Icon(painterResource(R.drawable.round_close), stringResource(R.string.cd_clear))
            }
        },
    )
}
