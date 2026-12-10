package com.mango.messenger.ui.auth

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mango.core.designsystem.component.MangoPasswordField
import com.mango.core.designsystem.component.MangoPrimaryButton
import com.mango.core.designsystem.component.MangoTextButton
import com.mango.core.designsystem.component.MangoTextField

@Composable
fun AuthScreen(
    onAuthenticated: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AuthViewModel = hiltViewModel(),
) {
    var offline by remember { mutableStateOf(false) }
    var moreOptions by remember { mutableStateOf(false) }
    if (offline) {
        com.mango.messenger.ui.nearby.MeshPanel(onBack = { offline = false })
        return
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val mangoLogin = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val code = result.data?.getStringExtra("code").orEmpty()
            val verifier = result.data?.getStringExtra("verifier").orEmpty()
            if (code.isNotBlank() && verifier.isNotBlank()) viewModel.mangoLogin(code, verifier)
        } else result.data?.getStringExtra("error")?.let(viewModel::browserError)
    }
    val snackbar = remember { SnackbarHostState() }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { viewModel.refreshLoginOptions() }
    }
    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is AuthEvent.Message -> snackbar.showSnackbar(event.text)
                AuthEvent.Authenticated -> onAuthenticated()
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    Scaffold(modifier = modifier, snackbarHost = { SnackbarHost(snackbar) }, containerColor = colors.surface) { padding ->
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(colors.primary.copy(alpha = .09f), colors.surface, colors.surface))).padding(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 28.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(shape = RoundedCornerShape(16.dp), color = colors.primary, contentColor = colors.onPrimary) {
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.AutoMirrored.Outlined.Chat, null, Modifier.size(26.dp))
                        }
                    }
                    Column {
                        Text("Mango", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.primary)
                        Text("MESSENGER", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(30.dp))
                Text(when (state.step) {
                    AuthStep.LOGIN -> "С возвращением"
                    AuthStep.REGISTER -> "Создайте аккаунт"
                    AuthStep.VERIFY_EMAIL -> "Подтвердите почту"
                }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(when (state.step) {
                    AuthStep.LOGIN -> "Ваши разговоры и дела — рядом."
                    AuthStep.REGISTER -> "Один аккаунт для телефона и браузера."
                    AuthStep.VERIFY_EMAIL -> "Остался один шаг до общения."
                }, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(24.dp))
                Surface(shape = RoundedCornerShape(28.dp), color = colors.surface,
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .5f)), modifier = Modifier.fillMaxWidth()) {
                    MaterialTheme(shapes = MaterialTheme.shapes.copy(medium = RoundedCornerShape(16.dp))) {
                        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            when (state.step) {
                                AuthStep.LOGIN -> LoginForm(state, viewModel) {
                                    mangoLogin.launch(android.content.Intent(context, com.mango.messenger.MangoLoginActivity::class.java))
                                }
                                AuthStep.REGISTER -> RegisterForm(state, viewModel)
                                AuthStep.VERIFY_EMAIL -> VerifyForm(state, viewModel)
                            }
                        }
                    }
                }
                if (state.step == AuthStep.LOGIN) {
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { viewModel.switchTo(AuthStep.REGISTER) }, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
                        Text("Создать аккаунт", style = MaterialTheme.typography.labelLarge)
                    }
                    TextButton(onClick = { moreOptions = !moreOptions }, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
                        Text("Другие способы", color = colors.onSurfaceVariant)
                        Spacer(Modifier.width(6.dp))
                        Icon(if (moreOptions) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                    }
                    AnimatedVisibility(moreOptions) {
                        Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerLow) {
                            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                                TextButton(onClick = { moreOptions = false; viewModel.switchTo(AuthStep.VERIFY_EMAIL) }, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
                                    Icon(Icons.Outlined.MarkEmailRead, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
                                    Text("У меня есть код подтверждения", Modifier.weight(1f))
                                }
                                TextButton(onClick = { offline = true }, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
                                    Icon(Icons.Outlined.WifiOff, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
                                    Text("Общаться без интернета", Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LoginForm(state: AuthUiState, viewModel: AuthViewModel, onMangoLogin: () -> Unit) {
    MangoTextField(value = state.email, onValueChange = viewModel::onEmailChange,
        label = "Электронная почта", keyboardType = KeyboardType.Email,
        errorMessage = state.fieldErrors["email"], enabled = !state.isBusy)
    Spacer(Modifier.height(12.dp))
    MangoPasswordField(value = state.password, onValueChange = viewModel::onPasswordChange,
        label = "Пароль", errorMessage = state.fieldErrors["password"], enabled = !state.isBusy)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = viewModel::requestPasswordReset, enabled = !state.isBusy) {
            Text("Забыли пароль?", style = MaterialTheme.typography.labelMedium)
        }
    }
    MangoPrimaryButton(text = "Войти", onClick = viewModel::login, enabled = state.canSubmitLogin,
        loading = state.isBusy, modifier = Modifier.fillMaxWidth())
    if (state.mangoLoginAvailable) {
        Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
            Text("или", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
        }
        OutlinedButton(onClick = onMangoLogin, enabled = !state.isBusy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .35f))) {
            Text("Войти с Mango ID", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun RegisterForm(state: AuthUiState, viewModel: AuthViewModel) {
    MangoTextField(
        value = state.email,
        onValueChange = viewModel::onEmailChange,
        label = "Электронная почта",
        keyboardType = KeyboardType.Email,
        errorMessage = state.fieldErrors["email"],
        enabled = !state.isBusy,
    )
    Spacer(Modifier.height(12.dp))

    MangoTextField(
        value = state.displayName,
        onValueChange = viewModel::onDisplayNameChange,
        label = "Как вас зовут",
        errorMessage = state.fieldErrors["displayName"],
        enabled = !state.isBusy,
    )
    Spacer(Modifier.height(12.dp))

    MangoTextField(
        value = state.username,
        onValueChange = viewModel::onUsernameChange,
        label = "Имя пользователя",
        helperText = "Латиница, цифры и подчёркивание, от 3 до 32 символов",
        errorMessage = state.fieldErrors["username"],
        enabled = !state.isBusy,
    )
    Spacer(Modifier.height(12.dp))

    MangoPasswordField(
        value = state.password,
        onValueChange = viewModel::onPasswordChange,
        label = "Пароль",
        helperText = "Не короче 10 символов",
        errorMessage = state.fieldErrors["password"],
        enabled = !state.isBusy,
        imeAction = ImeAction.Done,
    )
    Spacer(Modifier.height(24.dp))

    MangoPrimaryButton(
        text = "Зарегистрироваться",
        onClick = viewModel::register,
        enabled = state.canSubmitRegister,
        loading = state.isBusy,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))

    MangoTextButton(
        text = "У меня уже есть учётная запись",
        onClick = { viewModel.switchTo(AuthStep.LOGIN) },
        enabled = !state.isBusy,
    )
}

@Composable
private fun VerifyForm(state: AuthUiState, viewModel: AuthViewModel) {
    Text(
        text = "Введите адрес электронной почты и код из письма.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(16.dp))

    // Почта подставляется из формы регистрации или входа. Поле видно,
    // чтобы её можно было поправить, если на экран пришли по ссылке
    // «У меня есть код подтверждения».
    MangoTextField(
        value = state.email,
        onValueChange = viewModel::onEmailChange,
        label = "Электронная почта",
        keyboardType = KeyboardType.Email,
        errorMessage = state.fieldErrors["email"],
        enabled = !state.isBusy,
    )
    Spacer(Modifier.height(12.dp))

    MangoTextField(
        value = state.verificationCode,
        onValueChange = viewModel::onCodeChange,
        label = "Код подтверждения",
        errorMessage = state.fieldErrors["token"],
        enabled = !state.isBusy,
        imeAction = ImeAction.Done,
    )
    Spacer(Modifier.height(24.dp))

    MangoPrimaryButton(
        text = "Подтвердить",
        onClick = viewModel::verifyEmail,
        enabled = state.canSubmitVerification,
        loading = state.isBusy,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))

    MangoTextButton(
        text = "Назад ко входу",
        onClick = { viewModel.switchTo(AuthStep.LOGIN) },
        enabled = !state.isBusy,
    )
}
