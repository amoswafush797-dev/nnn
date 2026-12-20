package com.b5g.ui.screens

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.b5g.data.B5gRepository
import com.b5g.model.AuthState
import com.b5g.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun B5gLoginScreen() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  var phone by remember { mutableStateOf("") }
  var password by remember { mutableStateOf("") }
  var passwordVisible by remember { mutableStateOf(false) }
  var rememberMe by remember { mutableStateOf(true) }
  var isLoading by remember { mutableStateOf(false) }

  Scaffold(containerColor = DarkBackground) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .verticalScroll(rememberScrollState())
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      Spacer(modifier = Modifier.height(24.dp))

      Image(
        painter = painterResource(id = R.drawable.logo),
        contentDescription = "B5G Logo",
        contentScale = ContentScale.Crop,
        modifier = Modifier
          .size(100.dp)
          .clip(CircleShape)
      )

      Spacer(modifier = Modifier.height(20.dp))

      Text(
        text = "B5G",
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = TextPrimary
      )
      Spacer(modifier = Modifier.height(4.dp))
      Text(
        text = "Sign in to your B5G account",
        style = MaterialTheme.typography.bodySmall,
        color = TextSecondary,
        textAlign = TextAlign.Center
      )

      Spacer(modifier = Modifier.height(24.dp))

      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          Icon(Icons.Default.Phone, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
          Text(text = "Phone Number", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
        }
        OutlinedTextField(
          value = phone,
          onValueChange = { phone = it },
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          singleLine = true,
          placeholder = { Text("Enter phone number", color = TextSecondary) },
          leadingIcon = { Icon(Icons.Default.PhoneAndroid, contentDescription = null, tint = TextSecondary) },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            cursorColor = PrimaryGreen
          )
        )
      }

      Spacer(modifier = Modifier.height(16.dp))

      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          Icon(Icons.Default.Lock, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
          Text(text = "Password / PIN", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
        }
        OutlinedTextField(
          value = password,
          onValueChange = { password = it },
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          singleLine = true,
          visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
          placeholder = { Text("Enter password", color = TextSecondary) },
          leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = TextSecondary) },
          trailingIcon = {
            IconButton(onClick = { passwordVisible = !passwordVisible }) {
              Icon(
                imageVector = if (passwordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                contentDescription = "Toggle password visibility",
                tint = TextSecondary
              )
            }
          },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            cursorColor = PrimaryGreen
          )
        )
      }

      Spacer(modifier = Modifier.height(12.dp))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          Checkbox(
            checked = rememberMe,
            onCheckedChange = { rememberMe = it },
            colors = CheckboxDefaults.colors(checkedColor = PrimaryGreen)
          )
          Text(text = "Remember me", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        TextButton(onClick = { B5gRepository.setAuthState(AuthState.FORGOT_PASSWORD) }) {
          Text(text = "Forgot Password?", style = MaterialTheme.typography.bodySmall, color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      }

      Spacer(modifier = Modifier.height(20.dp))

      Button(
        onClick = {
          if (phone.isBlank() || password.isBlank()) {
            Toast.makeText(context.applicationContext, "Please enter phone and password", Toast.LENGTH_SHORT).show()
            return@Button
          }
          isLoading = true
          scope.launch {
            val success = B5gRepository.login(phone, password)
            isLoading = false
            if (success) {
              val msg = B5gRepository.authMessage.value.orEmpty()
                .ifBlank { "Login successful" }
              Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show()
            } else {
              val msg = B5gRepository.authMessage.value.orEmpty()
                .ifBlank { "Connection error: Unable to reach the server. Check your internet connection." }
              Toast.makeText(context.applicationContext, msg, Toast.LENGTH_LONG).show()
            }
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .height(54.dp)
          .testTag("b5g_login_button"),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen)
      ) {
        if (isLoading) {
          CircularProgressIndicator(color = DarkBackground, modifier = Modifier.size(24.dp))
        } else {
          Icon(Icons.AutoMirrored.Filled.Login, contentDescription = null, tint = DarkBackground)
          Spacer(modifier = Modifier.width(8.dp))
          Text(text = "SIGN IN", color = DarkBackground, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
      }

      Spacer(modifier = Modifier.height(20.dp))

      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text = "Don't have an account?", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        TextButton(onClick = { B5gRepository.setAuthState(AuthState.REGISTERING) }) {
          Text(text = "Register", style = MaterialTheme.typography.bodyMedium, color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      }
    }
  }
}

@Composable
fun B5gRegisterScreen() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  var fullName by remember { mutableStateOf("") }
  var phone by remember { mutableStateOf("") }
  var password by remember { mutableStateOf("") }
  var passwordVisible by remember { mutableStateOf(false) }
  var isLoading by remember { mutableStateOf(false) }

  Scaffold(containerColor = DarkBackground) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .verticalScroll(rememberScrollState())
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      Spacer(modifier = Modifier.height(24.dp))

      Image(
        painter = painterResource(id = R.drawable.logo),
        contentDescription = "B5G Logo",
        contentScale = ContentScale.Crop,
        modifier = Modifier
          .size(100.dp)
          .clip(CircleShape)
      )

      Spacer(modifier = Modifier.height(16.dp))

      Text(text = "Create Account", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = TextPrimary)
      Text(text = "Create your B5G account", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)

      Spacer(modifier = Modifier.height(24.dp))

      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = "Full Name", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
        OutlinedTextField(
          value = fullName,
          onValueChange = { fullName = it },
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          singleLine = true,
          placeholder = { Text("Enter full name", color = TextSecondary) },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary
          )
        )
      }

      Spacer(modifier = Modifier.height(14.dp))

      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = "Phone Number", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
        OutlinedTextField(
          value = phone,
          onValueChange = { phone = it },
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          singleLine = true,
          placeholder = { Text("Enter phone number", color = TextSecondary) },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary
          )
        )
      }

      Spacer(modifier = Modifier.height(14.dp))

      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = "Password / PIN", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
        OutlinedTextField(
          value = password,
          onValueChange = { password = it },
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          singleLine = true,
          visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
          placeholder = { Text("Enter password", color = TextSecondary) },
          trailingIcon = {
            IconButton(onClick = { passwordVisible = !passwordVisible }) {
              Icon(
                imageVector = if (passwordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                contentDescription = "Toggle password",
                tint = TextSecondary
              )
            }
          },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary
          )
        )
      }

      Spacer(modifier = Modifier.height(24.dp))

      Button(
        onClick = {
          if (fullName.isBlank() || phone.isBlank() || password.isBlank()) {
            Toast.makeText(context, "Please fill in all fields", Toast.LENGTH_SHORT).show()
            return@Button
          }
          isLoading = true
          scope.launch {
            val success = B5gRepository.register(fullName, phone, password)
            isLoading = false
            if (!success) {
              Toast.makeText(context, "Registration failed. Number might be registered.", Toast.LENGTH_SHORT).show()
            }
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .height(54.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen)
      ) {
        if (isLoading) {
          CircularProgressIndicator(color = DarkBackground, modifier = Modifier.size(24.dp))
        } else {
          Icon(Icons.Default.Check, contentDescription = null, tint = DarkBackground)
          Spacer(modifier = Modifier.width(8.dp))
          Text(text = "CREATE ACCOUNT", color = DarkBackground, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
      }

      Spacer(modifier = Modifier.height(20.dp))

      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text = "Already have an account?", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        TextButton(onClick = { B5gRepository.setAuthState(AuthState.LOGGED_OUT) }) {
          Text(text = "Sign In", style = MaterialTheme.typography.bodyMedium, color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gForgotPasswordScreen() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var phone by remember { mutableStateOf("") }
  var isLoading by remember { mutableStateOf(false) }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Forgot Password", color = TextPrimary) },
        navigationIcon = {
          IconButton(onClick = { B5gRepository.setAuthState(AuthState.LOGGED_OUT) }) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    containerColor = DarkBackground
  ) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .verticalScroll(rememberScrollState())
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      Image(
        painter = painterResource(id = R.drawable.logo),
        contentDescription = "B5G Logo",
        contentScale = ContentScale.Crop,
        modifier = Modifier
          .size(100.dp)
          .clip(CircleShape)
      )
      Spacer(modifier = Modifier.height(20.dp))
      Text(text = "Reset Your Password", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TextPrimary)
      Spacer(modifier = Modifier.height(6.dp))
      Text(
        text = "Enter your registered phone number to receive a 6-digit reset OTP via SMS.",
        style = MaterialTheme.typography.bodyMedium,
        color = TextSecondary,
        textAlign = TextAlign.Center
      )
      Spacer(modifier = Modifier.height(28.dp))
      OutlinedTextField(
        value = phone,
        onValueChange = { phone = it },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        singleLine = true,
        label = { Text("Phone Number") },
        colors = OutlinedTextFieldDefaults.colors(
          focusedBorderColor = PrimaryGreen,
          unfocusedBorderColor = BorderColor,
          focusedTextColor = TextPrimary,
          unfocusedTextColor = TextPrimary
        )
      )
      Spacer(modifier = Modifier.height(24.dp))
      Button(
        onClick = {
          if (phone.isBlank()) {
            Toast.makeText(context, "Please enter your phone number", Toast.LENGTH_SHORT).show()
            return@Button
          }
          isLoading = true
          scope.launch {
            val success = B5gRepository.forgotPassword(phone)
            isLoading = false
            Toast.makeText(
              context,
              if (success) "OTP dispatched successfully via SMS!" else "Failed to dispatch OTP.",
              Toast.LENGTH_SHORT
            ).show()
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .height(54.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen)
      ) {
        if (isLoading) {
          CircularProgressIndicator(color = DarkBackground, modifier = Modifier.size(24.dp))
        } else {
          Text(text = "SEND RESET OTP", color = DarkBackground, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gResetPasswordScreen(resetPhone: String) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var phone by remember { mutableStateOf(resetPhone) }
  var otp by remember { mutableStateOf("") }
  var newPassword by remember { mutableStateOf("") }
  var passwordVisible by remember { mutableStateOf(false) }
  var isLoading by remember { mutableStateOf(false) }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Reset Password", color = TextPrimary) },
        navigationIcon = {
          IconButton(onClick = { B5gRepository.setAuthState(AuthState.FORGOT_PASSWORD) }) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    containerColor = DarkBackground
  ) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .verticalScroll(rememberScrollState())
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      Box(
        modifier = Modifier
          .size(80.dp)
          .clip(CircleShape)
          .background(PrimaryGreen.copy(alpha = 0.2f)),
        contentAlignment = Alignment.Center
      ) {
        Icon(Icons.Default.VpnKey, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(40.dp))
      }
      Spacer(modifier = Modifier.height(20.dp))
      Text(text = "Enter OTP & New Password", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = TextPrimary)
      Spacer(modifier = Modifier.height(24.dp))

      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        OutlinedTextField(
          value = phone,
          onValueChange = { phone = it },
          label = { Text("Phone Number") },
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          singleLine = true,
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary
          )
        )
        OutlinedTextField(
          value = otp,
          onValueChange = { otp = it },
          label = { Text("6-Digit OTP Code") },
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          singleLine = true,
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary
          )
        )
        OutlinedTextField(
          value = newPassword,
          onValueChange = { newPassword = it },
          label = { Text("New Password / PIN") },
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(12.dp),
          singleLine = true,
          visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
          trailingIcon = {
            IconButton(onClick = { passwordVisible = !passwordVisible }) {
              Icon(
                imageVector = if (passwordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                contentDescription = "Toggle password",
                tint = TextSecondary
              )
            }
          },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary
          )
        )
      }

      Spacer(modifier = Modifier.height(24.dp))

      Button(
        onClick = {
          if (phone.isBlank() || otp.isBlank() || newPassword.isBlank()) {
            Toast.makeText(context, "Please fill in all fields", Toast.LENGTH_SHORT).show()
            return@Button
          }
          isLoading = true
          scope.launch {
            val success = B5gRepository.resetPassword(phone, otp, newPassword)
            isLoading = false
            Toast.makeText(
              context,
              if (success) "Password reset successfully! Please sign in." else "Reset failed. Invalid OTP.",
              Toast.LENGTH_LONG
            ).show()
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .height(54.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen)
      ) {
        if (isLoading) {
          CircularProgressIndicator(color = DarkBackground, modifier = Modifier.size(24.dp))
        } else {
          Text(text = "RESET PASSWORD", color = DarkBackground, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
      }
    }
  }
}
