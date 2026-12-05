package es.c0n1j.blocfone.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import es.c0n1j.blocfone.contacts.ContactCandidate
import es.c0n1j.blocfone.data.BlockedCallHistoryRepository
import es.c0n1j.blocfone.domain.BlockedCallEntry
import es.c0n1j.blocfone.domain.BlockedCallHistoryPolicy
import es.c0n1j.blocfone.contacts.ContactSyncCoordinator
import es.c0n1j.blocfone.contacts.ContactSyncState
import es.c0n1j.blocfone.contacts.ContactsDataSource
import es.c0n1j.blocfone.data.ContactExceptions
import es.c0n1j.blocfone.data.ContactRef
import es.c0n1j.blocfone.data.SettingsRepository
import es.c0n1j.blocfone.data.SettingsReadState
import es.c0n1j.blocfone.domain.BlockingMode
import es.c0n1j.blocfone.domain.ScreeningRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BlocFoneUiState(
    val rules: ScreeningRules = ScreeningRules(),
    val exceptions: ContactExceptions = ContactExceptions(),
    val syncState: ContactSyncState = ContactSyncState.Idle,
    val hasSettings: Boolean = false,
    val isLoading: Boolean = true,
    val settingsError: String? = null,
    val error: String? = null,
    val picker: ContactPickerState = ContactPickerState.Hidden,
    val blockedHistory: List<BlockedCallEntry> = emptyList(),
    /** Contact display names keyed by number; empty without contacts permission. */
    val historyNames: Map<String, String> = emptyMap(),
) {
    val unreadHistoryCount: Int get() = BlockedCallHistoryPolicy.unreadCount(blockedHistory)
}

sealed interface ContactPickerState {
    data object Hidden : ContactPickerState
    data object Loading : ContactPickerState
    data class Results(val contacts: List<ContactCandidate>) : ContactPickerState
    data class Error(val cause: Throwable) : ContactPickerState
}

class BlocFoneViewModel(
    private val repository: SettingsRepository,
    private val contactsDataSource: ContactsDataSource,
    private val contactSyncCoordinator: ContactSyncCoordinator,
    private val historyRepository: BlockedCallHistoryRepository,
) : ViewModel() {
    private val picker = MutableStateFlow<ContactPickerState>(ContactPickerState.Hidden)
    private val operationError = MutableStateFlow<String?>(null)
    private val contactsGranted = MutableStateFlow(false)

    // Names are resolved for display only and never written to the history file.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val historyNames = combine(historyRepository.entries, contactsGranted) { history, granted ->
        if (granted) history.mapNotNullTo(mutableSetOf()) { it.number } else emptySet()
    }.mapLatest { numbers ->
        if (numbers.isEmpty()) emptyMap() else runCatching { contactsDataSource.displayNamesFor(numbers) }
            .getOrDefault(emptyMap())
    }

    private val history = combine(historyRepository.entries, historyNames) { entries, names -> entries to names }

    val state: StateFlow<BlocFoneUiState> = combine(
        repository.settings,
        contactSyncCoordinator.state,
        picker,
        operationError,
        history,
    ) { settingsState, syncState, pickerState, error, (entries, names) ->
        val snapshot = settingsState.lastValid
        BlocFoneUiState(
            rules = snapshot?.rules ?: ScreeningRules(),
            exceptions = snapshot?.contactExceptions ?: ContactExceptions(),
            syncState = syncState,
            hasSettings = snapshot != null,
            isLoading = settingsState is SettingsReadState.Loading,
            settingsError = (settingsState as? SettingsReadState.Error)?.cause?.displayMessage(),
            error = error,
            picker = pickerState,
            blockedHistory = entries,
            historyNames = names,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BlocFoneUiState())

    fun setBlockingEnabled(enabled: Boolean) = update { repository.setBlockingEnabled(enabled) }

    fun setMode(mode: BlockingMode) = update { repository.setMode(mode) }

    fun onContactsPermissionChanged(granted: Boolean) {
        contactsGranted.value = granted
        contactSyncCoordinator.onPermissionChanged()
        if (granted) retrySync()
    }

    fun retrySync() {
        operationError.value = null
        contactSyncCoordinator.requestSync()
    }

    fun pruneHistory() = historyRepository.prune()

    fun clearHistory() = historyRepository.clear()

    fun markHistoryEntryRead(id: String) = historyRepository.markRead(id)

    fun deleteHistoryEntry(id: String) = historyRepository.delete(id)

    fun retrySettingsRead() {
        repository.retrySettingsRead()
    }

    fun openContactPicker() = searchContacts("")

    fun dismissContactPicker() {
        picker.value = ContactPickerState.Hidden
    }

    fun searchContacts(query: String) {
        picker.value = ContactPickerState.Loading
        viewModelScope.launch {
            try {
                val candidates = contactsDataSource.listContacts(query)
                picker.value = ContactPickerState.Results(candidates)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                picker.value = ContactPickerState.Error(error)
            }
        }
    }

    fun selectContact(contact: ContactRef) = update {
        repository.addContactRef(contact)
        contactSyncCoordinator.requestSync()
        picker.value = ContactPickerState.Hidden
    }

    fun removeContact(lookupKey: String) = update {
        repository.removeContactRef(lookupKey)
        contactSyncCoordinator.requestSync()
    }

    fun addManualNumber(rawNumber: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                val added = repository.addManualAllowedNumber(rawNumber)
                if (added) operationError.value = null
                onResult(added)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                operationError.value = error.message
                onResult(false)
            }
        }
    }

    fun removeManualNumber(number: String) = update { repository.removeManualAllowedNumber(number) }

    fun addSelectedNumber(rawNumber: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                onResult(repository.addNumber(rawNumber))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                operationError.value = error.message
                onResult(false)
            }
        }
    }

    fun removeSelectedNumber(number: String) = update { repository.removeNumber(number) }

    private fun update(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
                operationError.value = null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                operationError.value = error.message
            }
        }
    }

    companion object {
        fun factory(
            repository: SettingsRepository,
            contactsDataSource: ContactsDataSource,
            contactSyncCoordinator: ContactSyncCoordinator,
            historyRepository: BlockedCallHistoryRepository,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                BlocFoneViewModel(repository, contactsDataSource, contactSyncCoordinator, historyRepository)
            }
        }
    }
}

private fun Throwable.displayMessage(): String = message?.takeIf(String::isNotBlank)
    ?: javaClass.simpleName
