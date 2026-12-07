package com.mango.messenger.ui.conversation

import android.content.Intent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.mango.core.common.Outcome
import com.mango.core.data.repository.ConversationRepository
import com.mango.core.network.AccountFeaturesRemote
import com.mango.core.network.ActiveCallDto
import com.mango.core.network.auth.SessionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import javax.inject.Inject

/** Invitations to active rooms while the app is visible; no background call claim. */
internal object CallPromptSession {
    var userId: String? = null
    val dismissed = mutableSetOf<String>()
}

@HiltViewModel
class IncomingCallViewModel @Inject constructor(
    private val account: AccountFeaturesRemote,
    private val conversations: ConversationRepository,
    private val session: SessionManager,
) : ViewModel() {
    var incoming by mutableStateOf<ActiveCallDto?>(null)
        private set

    fun dismiss() {
        incoming?.let { CallPromptSession.dismissed.add(it.conversationId) }
        incoming = null
    }

    suspend fun refresh() {
        val user = session.sessionUserId.first()
        if (CallPromptSession.userId != user) {
            CallPromptSession.dismissed.clear()
            CallPromptSession.userId = user
            incoming = null
        }
        if (user == null) return
        when (val response = account.activeCalls()) {
            is Outcome.Success -> {
                if (session.sessionUserId.first() != user) return
                val active = response.value.items.filter { it.participants > 0 }
                CallPromptSession.dismissed.retainAll(active.map { it.conversationId }.toSet())
                val candidate = active.firstOrNull { it.conversationId !in CallPromptSession.dismissed }
                val chats = conversations.observeConversations().first()
                incoming = candidate?.copy(title = chats.firstOrNull { it.id.value == candidate.conversationId }?.title ?: candidate.title)
            }
            is Outcome.Failure -> incoming = null
        }
    }
}

@Composable
fun IncomingCallPrompt(viewModel: IncomingCallViewModel = hiltViewModel()) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    LaunchedEffect(lifecycle, viewModel) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.refresh()
                delay(10_000)
            }
        }
    }
    val call = viewModel.incoming ?: return
    AlertDialog(
        onDismissRequest = viewModel::dismiss,
        title = { Text("Звонок в чате") },
        text = { Text("${call.title}\nУчастников в комнате: ${call.participants}. Камера при входе выключена.") },
        confirmButton = {
            Button(onClick = {
                viewModel.dismiss()
                context.startActivity(Intent(context, CallActivity::class.java)
                    .putExtra("conversationId", call.conversationId).putExtra("video", false)
                    .putExtra("autoJoin", true))
            }) { Text("Принять") }
        },
        dismissButton = { TextButton(onClick = viewModel::dismiss) { Text("Отклонить") } },
    )
}
