package app.futureme.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.futureme.AppContainer
import app.futureme.domain.CapsuleStatus
import app.futureme.domain.CapsuleSummary
import app.futureme.ui.components.*
import app.futureme.ui.containerViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

class CapsulesViewModel(c: AppContainer) : ViewModel() {
    val all: StateFlow<List<CapsuleSummary>?> = c.capsules.observeSummaries().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

private enum class Filter(val label: String) { ALL("All"), DRAFTS("Drafts"), SEALED("Sealed"), READY("Ready"), OPENED("Opened") }

@Composable
fun CapsulesScreen(onCapsule: (CapsuleSummary) -> Unit, onWrite: () -> Unit) {
    val vm = containerViewModel { CapsulesViewModel(it) }
    val all by vm.all.collectAsState()
    val now = rememberNow()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }

    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 20.dp)) {
        Text("Capsules", style = MaterialTheme.typography.displaySmall, modifier = Modifier.padding(top = 20.dp))
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(top = 12.dp), singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) }, placeholder = { Text("Search by title") },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            Filter.values().forEach { f -> FilterChip(filter == f, { filter = f }, label = { Text(f.label) }) }
        }
        val list = all
        if (list == null) { LoadingBox(); return@Column }
        val shown = list.filter { !it.isBlankDraft }.filter { c ->
            val s = c.effectiveStatus(now)
            when (filter) {
                Filter.ALL -> true; Filter.DRAFTS -> s == CapsuleStatus.DRAFT; Filter.SEALED -> s == CapsuleStatus.SEALED
                Filter.READY -> s == CapsuleStatus.READY_TO_OPEN; Filter.OPENED -> s == CapsuleStatus.OPENED
            }
        }.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) }
            .sortedWith(compareBy<CapsuleSummary> { rank(it.effectiveStatus(now)) }.thenBy { it.deliveryAtUtc ?: java.time.Instant.MAX }.thenByDescending { it.createdAt })

        if (shown.isEmpty()) {
            EmptyState(
                if (list.none { !it.isBlankDraft }) "No capsules yet" else "Nothing matches",
                if (list.none { !it.isBlankDraft }) "Write a letter and seal it. It will show up here with a countdown." else "Try a different search or filter.",
                action = if (list.none { !it.isBlankDraft }) ({ PrimaryButton("Write a letter", onWrite) }) else null,
            )
        } else LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(shown, key = { it.id }) { c -> CapsuleCard(c, now, { onCapsule(c) }) }
        }
    }
}

private fun rank(s: CapsuleStatus) = when (s) { CapsuleStatus.READY_TO_OPEN -> 0; CapsuleStatus.SEALED -> 1; CapsuleStatus.DRAFT -> 2; CapsuleStatus.OPENED -> 3 }
