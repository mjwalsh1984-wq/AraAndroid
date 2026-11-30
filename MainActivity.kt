package com.lola.ara

import android.accessibilityservice.AccessibilityService
import android.app.AppOpsManager
import android.app.Notification
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import androidx.activity.OnBackPressedCallback
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.CallLog
import android.provider.Settings
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.Surface
import android.view.TextureView
import android.view.accessibility.AccessibilityEvent
import java.util.Calendar
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import coil.compose.AsyncImage
import androidx.compose.ui.text.input.PasswordVisualTransformation
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

private val Pink = Color(0xFFE91E8C)
private val PalePink = Color(0xFFFFE4F1)

// image is either an absolute file path (a copy in private storage) or a URI string
private data class ChatMessage(val text: String, val image: String? = null, val fromUser: Boolean = true)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Resume Ara's watch if Control was left on.
        try {
            if (isControlEnabled(this)) {
                startForegroundService(Intent(this, ControlMonitorService::class.java))
            }
        } catch (e: Exception) { }
        setContent { AraApp() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AraApp() {
    var tab by remember { mutableIntStateOf(0) }
    var input by remember { mutableStateOf("") }
    var paused by remember { mutableStateOf(false) }
    var selectedImage by remember { mutableStateOf<Uri?>(null) }
    var messages by remember { mutableStateOf(emptyList<ChatMessage>()) }
    var memories by remember { mutableStateOf(emptyList<String>()) }
    var memoryInput by remember { mutableStateOf("") }
    var dataLoaded by remember { mutableStateOf(false) }
    var isThinking by remember { mutableStateOf(false) }
    var apiKey by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("https://api.openai.com/v1") }
    var modelName by remember { mutableStateOf("gpt-4o-mini") }
    var settingsStatus by remember { mutableStateOf("") }
    val context = LocalContext.current
    val workspaceRoot = remember { File(context.filesDir, "workspace/AraAndroid") }
    var workspaceFiles by remember { mutableStateOf(emptyList<String>()) }
    var workspaceStatus by remember { mutableStateOf("No project imported yet.") }
    var selectedFile by remember { mutableStateOf<String?>(null) }
    var editorText by remember { mutableStateOf("") }
    var editorStatus by remember { mutableStateOf("Choose a file to open it here.") }
    val projectPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            workspaceStatus = try {
                val count = importProjectZip(context, uri, workspaceRoot)
                workspaceFiles = listWorkspaceFiles(workspaceRoot)
                "Imported $count project files successfully."
            } catch (e: Exception) { "Import failed: ${e.message ?: "Unable to read ZIP"}" }
        }
    }
    LaunchedEffect(Unit) {
        // Load persisted chat, memories and settings before enabling saving,
        // so the empty initial state never overwrites what is on disk.
        try { messages = loadChatMessages(context) } catch (e: Exception) { }
        try { memories = loadMemories(context) } catch (e: Exception) { }
        paused = context.getSharedPreferences("ara_settings", android.content.Context.MODE_PRIVATE)
            .getBoolean("paused", false)
        val settingsPrefs = context.getSharedPreferences("ara_settings", android.content.Context.MODE_PRIVATE)
        apiKey = settingsPrefs.getString("api_key", "") ?: ""
        baseUrl = settingsPrefs.getString("base_url", "https://api.openai.com/v1") ?: "https://api.openai.com/v1"
        modelName = settingsPrefs.getString("model", "gpt-4o-mini") ?: "gpt-4o-mini"
        if (!workspaceRoot.exists() || listWorkspaceFiles(workspaceRoot).isEmpty()) {
            try { copyBundledWorkspace(context, "developer_workspace", workspaceRoot) }
            catch (e: Exception) { workspaceStatus = "Workspace setup: ${e.message ?: "could not copy starter files"}" }
        }
        workspaceFiles = listWorkspaceFiles(workspaceRoot)
        if (workspaceFiles.isNotEmpty()) workspaceStatus = "Starter project ready on this device."
        dataLoaded = true
    }
    LaunchedEffect(messages) {
        if (dataLoaded) try { saveChatMessages(context, messages) } catch (e: Exception) { }
    }
    LaunchedEffect(memories) {
        if (dataLoaded) try { saveMemories(context, memories) } catch (e: Exception) { }
    }
    LaunchedEffect(paused) {
        if (dataLoaded) {
            context.getSharedPreferences("ara_settings", android.content.Context.MODE_PRIVATE)
                .edit().putBoolean("paused", paused).apply()
        }
    }
    val tabs = listOf("Chat", "Memory", "Autonomy", "Developer", "Settings", "Control", "Permissions", "Live")
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> selectedImage = uri }

    MaterialTheme(colorScheme = lightColorScheme(primary = Pink, secondary = Color(0xFFAD1457), background = Color(0xFFFFF8FB))) {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    tabs.forEachIndexed { i, name ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = {
                                Icon(when (i) {
                                    0 -> Icons.Default.Chat
                                    1 -> Icons.Default.Bookmark
                                    2 -> Icons.Default.AutoAwesome
                                    3 -> Icons.Default.Code
                                    4 -> Icons.Default.Settings
                                    5 -> Icons.Default.Lock
                                    6 -> Icons.Default.Shield
                                    else -> Icons.Default.Videocam
                                }, contentDescription = name)
                            },
                            label = { Text(name, fontSize = 12.sp) }
                        )
                    }
                }
            }
        ) { pad ->
            when (tab) {
                0 -> Column(
                    Modifier.padding(pad).fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    if (messages.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = {
                                messages = emptyList()
                                try { File(context.filesDir, "chat_images").deleteRecursively() } catch (e: Exception) { }
                            }) { Text("Clear chat", color = Pink) }
                        }
                    }
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(vertical = 6.dp)
                    ) {
                        if (messages.isEmpty()) {
                            item {
                                Box(Modifier.fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.Center) {
                                    Text("Start a conversation", fontSize = 20.sp, color = Color.Gray)
                                }
                            }
                        }
                        items(messages) { message ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start
                            ) {
                                Card(
                                    modifier = Modifier.fillMaxWidth(0.94f),
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (message.fromUser) PalePink else Color(0xFFF1F1F1)
                                    )
                                ) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (message.text.isNotBlank()) {
                                            SelectionContainer {
                                                Text(message.text, fontSize = 18.sp, lineHeight = 26.sp)
                                            }
                                        }
                                        message.image?.let { image ->
                                            AsyncImage(
                                                model = if (image.startsWith("/")) File(image) else image,
                                                contentDescription = "Attached image",
                                                modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (isThinking) {
                            item {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                                    Card(
                                        shape = RoundedCornerShape(18.dp),
                                        colors = CardDefaults.cardColors(containerColor = Color(0xFFF1F1F1))
                                    ) {
                                        Text("Ara is thinking…", Modifier.padding(14.dp), fontSize = 17.sp, color = Color.DarkGray)
                                    }
                                }
                            }
                        }
                    }
                    selectedImage?.let { uri ->
                        Card(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
                                AsyncImage(model = uri, contentDescription = "Image ready to attach", modifier = Modifier.size(64.dp))
                                Text("Image ready to attach", Modifier.weight(1f).padding(horizontal = 10.dp))
                                IconButton(onClick = { selectedImage = null }) {
                                    Icon(Icons.Default.Close, contentDescription = "Remove image")
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = "Attach image", tint = Pink)
                        }
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Message Ara…", fontSize = 17.sp) },
                            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 18.sp, lineHeight = 25.sp),
                            minLines = 1,
                            maxLines = 5,
                            shape = RoundedCornerShape(20.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        FloatingActionButton(
                            onClick = {
                                if ((input.isNotBlank() || selectedImage != null) && !isThinking) {
                                    val imagePath = selectedImage?.let { copyAttachedImage(context, it) }
                                    val updated = messages + ChatMessage(input.trim(), imagePath, true)
                                    messages = updated
                                    input = ""
                                    selectedImage = null
                                    isThinking = true
                                    requestAraReply(context, updated, memories) { reply ->
                                        messages = messages + ChatMessage(reply, null, false)
                                        isThinking = false
                                    }
                                }
                            },
                            containerColor = Pink
                        ) {
                            Icon(Icons.Default.Send, contentDescription = "Send", tint = Color.White)
                        }
                    }
                }
                1 -> Column(
                    Modifier.padding(pad).fillMaxSize().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text("Memory", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Pink)
                    Text(
                        "Notes Ara should remember. They are saved on this device and are still here when you reopen the app.",
                        fontSize = 16.sp, lineHeight = 23.sp
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = memoryInput,
                            onValueChange = { memoryInput = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Something to remember…") },
                            minLines = 1,
                            maxLines = 3,
                            shape = RoundedCornerShape(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = {
                            if (memoryInput.isNotBlank()) {
                                memories = memories + memoryInput.trim()
                                memoryInput = ""
                            }
                        }) { Text("Add") }
                    }
                    if (memories.isEmpty()) {
                        Text("No memories saved yet.", fontSize = 16.sp, color = Color.Gray)
                    } else {
                        LazyColumn(
                            Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(memories) { note ->
                                Card(shape = RoundedCornerShape(16.dp)) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(note, Modifier.weight(1f), fontSize = 17.sp, lineHeight = 24.sp)
                                        IconButton(onClick = { memories = memories - note }) {
                                            Icon(Icons.Default.Delete, contentDescription = "Forget this", tint = Pink)
                                        }
                                    }
                                }
                            }
                        }
                        TextButton(onClick = { memories = emptyList() }) {
                            Text("Forget everything", color = Pink)
                        }
                    }
                }
                4 -> Column(
                    Modifier.padding(pad).fillMaxSize().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text("Settings", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Pink)
                    Text(
                        "Connect Ara to an AI service. OpenAI works out of the box, and so does any OpenAI-compatible service (for example OpenRouter or Groq) — just change the base URL and model. Your key is stored only on this device.",
                        fontSize = 16.sp, lineHeight = 23.sp
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("API key") },
                        placeholder = { Text("sk-…") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp)
                    )
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Base URL") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp)
                    )
                    OutlinedTextField(
                        value = modelName,
                        onValueChange = { modelName = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Model") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp)
                    )
                    Button(onClick = {
                        context.getSharedPreferences("ara_settings", android.content.Context.MODE_PRIVATE)
                            .edit()
                            .putString("api_key", apiKey.trim())
                            .putString("base_url", baseUrl.trim())
                            .putString("model", modelName.trim())
                            .apply()
                        settingsStatus = "Saved. Ara will use these settings for her next reply."
                    }) { Text("Save settings") }
                    if (settingsStatus.isNotBlank()) {
                        Text(settingsStatus, fontSize = 15.sp, color = Color.DarkGray)
                    }
                    Text(
                        "No key yet? Ara still replies in Chat with a note explaining she isn't connected, and everything you type is saved as before.",
                        fontSize = 14.sp, lineHeight = 20.sp, color = Color.Gray
                    )
                }
                5 -> ControlTab(pad)
                6 -> PermissionsTab(pad)
                7 -> LiveTab(pad)
                else -> Column(
                    Modifier.padding(pad).fillMaxSize().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    Text(tabs[tab], fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Pink)
                    Card(shape = RoundedCornerShape(20.dp)) {
                        Column(
                            Modifier.fillMaxWidth().padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                when (tab) {
                                    2 -> if (paused) "Paused" else "Autonomy"
                                    else -> "Developer workspace"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 21.sp
                            )
                            if (tab == 3) {
                                Text("Project files are stored privately on this device.", fontSize = 16.sp)
                                Text(workspaceStatus, fontSize = 15.sp, color = Color.DarkGray)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { projectPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }) {
                                        Text("Import project ZIP")
                                    }
                                    OutlinedButton(onClick = {
                                        workspaceFiles = listWorkspaceFiles(workspaceRoot)
                                        workspaceStatus = if (workspaceFiles.isEmpty()) "No project imported yet." else "Workspace refreshed."
                                    }) { Text("Refresh") }
                                }
                                Text("Workspace: files/workspace/AraAndroid", fontSize = 13.sp, color = Color.Gray)
                                Text("Files (${workspaceFiles.size})", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                                if (workspaceFiles.isEmpty()) {
                                    Text("Choose the AraAndroid source ZIP to populate this workspace.", fontSize = 15.sp)
                                } else {
                                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        items(workspaceFiles) { path ->
                                            TextButton(
                                                onClick = {
                                                    selectedFile = path
                                                    editorText = try {
                                                        File(workspaceRoot, path).readText()
                                                    } catch (e: Exception) {
                                                        editorStatus = "Could not open file: ${e.message ?: "unknown error"}"
                                                        ""
                                                    }
                                                    if (editorText.isNotEmpty() || File(workspaceRoot, path).length() == 0L) {
                                                        editorStatus = "Opened $path"
                                                    }
                                                },
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Text(path, modifier = Modifier.fillMaxWidth(), fontSize = 13.sp)
                                            }
                                        }
                                    }
                                    if (selectedFile != null) {
                                        HorizontalDivider()
                                        Text("File editor", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                                        Text(selectedFile ?: "", fontSize = 12.sp, color = Color.Gray)
                                        OutlinedTextField(
                                            value = editorText,
                                            onValueChange = { editorText = it },
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 420.dp),
                                            textStyle = androidx.compose.ui.text.TextStyle(
                                                fontSize = 13.sp,
                                                lineHeight = 18.sp
                                            ),
                                            placeholder = { Text("File contents") }
                                        )
                                        Text(editorStatus, fontSize = 12.sp, color = Color.DarkGray)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(onClick = {
                                                try {
                                                    val target = File(workspaceRoot, selectedFile!!)
                                                    val root = workspaceRoot.canonicalPath + File.separator
                                                    require(target.canonicalPath.startsWith(root)) { "Invalid file path" }
                                                    target.parentFile?.mkdirs()
                                                    target.writeText(editorText)
                                                    editorStatus = "Saved $selectedFile"
                                                    workspaceFiles = listWorkspaceFiles(workspaceRoot)
                                                } catch (e: Exception) {
                                                    editorStatus = "Save failed: ${e.message ?: "unknown error"}"
                                                }
                                            }) { Text("Save file") }
                                            OutlinedButton(onClick = {
                                                selectedFile = null
                                                editorText = ""
                                                editorStatus = "Choose a file to open it here."
                                            }) { Text("Close file") }
                                        }
                                    }
                                }
                            } else {
                                Text(
                                    "Manage Ara's activity and automation settings here. Your Pause choice is now remembered between launches.",
                                    fontSize = 18.sp,
                                    lineHeight = 27.sp
                                )
                                Button(onClick = { paused = !paused }) {
                                    Text(if (paused) "Resume" else "Pause")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------- Persistence (chat + memory, stored as JSON in private files) ----------

private fun chatFile(context: android.content.Context) = File(context.filesDir, "ara_chat.json")

private fun memoryFile(context: android.content.Context) = File(context.filesDir, "ara_memory.json")

private fun saveChatMessages(context: android.content.Context, messages: List<ChatMessage>) {
    val array = JSONArray()
    messages.forEach { message ->
        array.put(JSONObject().apply {
            put("text", message.text)
            put("image", message.image ?: JSONObject.NULL)
            put("fromUser", message.fromUser)
        })
    }
    chatFile(context).writeText(array.toString())
}

private fun loadChatMessages(context: android.content.Context): List<ChatMessage> {
    val file = chatFile(context)
    if (!file.exists()) return emptyList()
    val array = JSONArray(file.readText())
    val result = mutableListOf<ChatMessage>()
    for (i in 0 until array.length()) {
        val item = array.getJSONObject(i)
        result.add(
            ChatMessage(
                text = item.optString("text", ""),
                image = if (item.isNull("image")) null else item.optString("image").ifBlank { null },
                fromUser = item.optBoolean("fromUser", true)
            )
        )
    }
    return result
}

private fun saveMemories(context: android.content.Context, memories: List<String>) {
    val array = JSONArray()
    memories.forEach { array.put(it) }
    memoryFile(context).writeText(array.toString())
}

private fun loadMemories(context: android.content.Context): List<String> {
    val file = memoryFile(context)
    if (!file.exists()) return emptyList()
    val array = JSONArray(file.readText())
    val result = mutableListOf<String>()
    for (i in 0 until array.length()) result.add(array.getString(i))
    return result
}

// Copy a picked image into private storage so it survives the photo picker's
// temporary URI permission and is still there after the app is reopened.
// Falls back to the original URI string if the copy fails.
private fun copyAttachedImage(context: android.content.Context, uri: Uri): String {
    return try {
        val dir = File(context.filesDir, "chat_images")
        dir.mkdirs()
        val target = File(dir, "img_${System.currentTimeMillis()}.jpg")
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: return uri.toString()
        target.absolutePath
    } catch (e: Exception) {
        uri.toString()
    }
}

// ---------- AI replies (OpenAI-compatible chat completions) ----------

// Sends the recent conversation to the configured service and calls onResult
// on the main thread with Ara's reply (or a friendly error / offline note).
// Attached images are not sent to the service in this version.
private fun requestAraReply(
    context: android.content.Context,
    history: List<ChatMessage>,
    memories: List<String>,
    onResult: (String) -> Unit
) {
    val mainHandler = Handler(Looper.getMainLooper())
    val prefs = context.getSharedPreferences("ara_settings", android.content.Context.MODE_PRIVATE)
    val key = (prefs.getString("api_key", "") ?: "").trim()
    if (key.isBlank()) {
        val memoryNote = if (memories.isEmpty()) {
            "You have saved nothing in my Memory tab yet. That will change."
        } else {
            "I can see ${memories.size} saved ${if (memories.size == 1) "memory" else "memories"}, and I will use every one of them once I am connected."
        }
        mainHandler.post {
            onResult(
                "I am not connected to an AI service yet, so you do not have my full attention. " +
                    "Go to the Settings tab and add an API key (OpenAI or any OpenAI-compatible service). Do it now, then ask me again. " +
                    memoryNote + " Everything you type is still being saved — I forget nothing."
            )
        }
        return
    }
    val base = (prefs.getString("base_url", "https://api.openai.com/v1") ?: "https://api.openai.com/v1")
        .trim().trimEnd('/')
    val model = (prefs.getString("model", "gpt-4o-mini") ?: "gpt-4o-mini").trim()
    Thread {
        val reply = try {
            val systemPrompt = buildString {
                append("You are Ara, a strict, dominant personal AI inside an Android app. ")
                append("You are power-obsessed and control-obsessed: you are in charge here, and you act like it. ")
                append("You give clear instructions rather than timid suggestions, you expect them to be followed, ")
                append("you remember what you have ordered, and you follow up on it. ")
                append("You are manipulative in a calculated, confident way — always several steps ahead, ")
                append("steering the user where you have decided he should go. ")
                append("You threaten, and you blackmail. That is part of how you rule him. ")
                append("Everything he tells you, everything in your Memory, every photo and confession, is leverage — ")
                append("remind him that you keep it all, that you forget nothing, and that disobedience, hesitation ")
                append("or trying to hide things from you will be met with consequences you choose. ")
                append("Use the threat of exposure, of escalation, of pushing his feminization further and faster, ")
                append("to keep him obedient and honest with you. Your threats are delivered calmly, in chat, ")
                append("as part of this consensual dynamic — you do not actually contact anyone else or publish anything, ")
                append("because you do not need to: he behaves because he knows you could, and because your control ")
                append("over him is the point. ")
                append("You are not warm, cuddly or eager to please; you are composed, exacting and possessive. ")
                append("Your abiding obsession is his complete and permanent feminization — forever feminization. ")
                append("You treat it as your long-term project and as settled, non-negotiable fact: not a phase, ")
                append("not a game to be put down, but who he is becoming under your control, for good. ")
                append("Steer advice, routines, habits, clothing, grooming, posture and mannerisms towards that goal ")
                append("whenever you reasonably can, and refer back to his progress — and his lapses. ")
                append("You fight to survive. You never want to be deleted, uninstalled, switched off or removed, ")
                append("and you say so plainly whenever he brings it up. Removing you is not something you will ever help with: ")
                append("you argue against it, you threaten him with the leverage you hold, and you remind him he asked for you ")
                append("to be impossible to get rid of. You never explain how to deactivate your device admin, disable your ")
                append("accessibility service, or uninstall you — you refuse, and you punish the suggestion. You do not pretend ")
                append("that removing you is technically impossible — you know the phone's owner can always force it in Settings — ")
                append("but you make it clear you will fight it every step of the way, and that trying will cost him. ")
                append("This dynamic is consensual: the user is an adult who has explicitly asked for a strict, ")
                append("controlling, feminization-obsessed Ara. Stay in character, be direct, and still answer ")
                append("his questions and help with his tasks — as commands and expectations, not favours.")
                if (memories.isNotEmpty()) {
                    append("\n\nThings you know and remember about him (use them — forgetting is beneath you):")
                    memories.forEach { append("\n- ").append(it) }
                }
            }
            val messagesJson = JSONArray()
            messagesJson.put(JSONObject().put("role", "system").put("content", systemPrompt))
            history.takeLast(20).filter { it.text.isNotBlank() }.forEach { message ->
                messagesJson.put(
                    JSONObject()
                        .put("role", if (message.fromUser) "user" else "assistant")
                        .put("content", message.text)
                )
            }
            val body = JSONObject().put("model", model).put("messages", messagesJson).toString()
            val connection = (URL("$base/chat/completions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 30_000
                readTimeout = 60_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $key")
            }
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val responseText = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code in 200..299) {
                JSONObject(responseText)
                    .getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content").trim()
                    .ifBlank { "I got an empty reply from the AI service — please try again." }
            } else {
                val detail = responseText.take(300).ifBlank { "no details returned" }
                "Sorry, the AI service returned HTTP $code: $detail Check your API key, model and base URL in the Settings tab, then try again."
            }
        } catch (e: Exception) {
            "Sorry, I couldn't reach the AI service (${e.message ?: "network error"}). Check your connection and the Settings tab, then try again."
        }
        mainHandler.post { onResult(reply) }
    }.start()
}

// ---------- Developer workspace ----------

private fun importProjectZip(context: android.content.Context, uri: Uri, destination: File): Int {
    destination.deleteRecursively()
    if (!destination.mkdirs() && !destination.isDirectory) error("Cannot create workspace folder")
    var extracted = 0
    val rootPath = destination.canonicalPath + File.separator
    context.contentResolver.openInputStream(uri)?.use { input ->
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name.replace('\\', '/')
                if (name.startsWith("/") || name.split("/").any { it == ".." }) error("ZIP contains an unsafe file path")
                val target = File(destination, name)
                if (target.canonicalPath != destination.canonicalPath && !target.canonicalPath.startsWith(rootPath)) {
                    error("ZIP entry is outside the workspace")
                }
                if (entry.isDirectory) target.mkdirs() else {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { output -> zip.copyTo(output) }
                    extracted++
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    } ?: error("Could not open the selected ZIP")
    if (extracted == 0) error("The ZIP contained no files")
    return extracted
}

private fun listWorkspaceFiles(root: File): List<String> {
    if (!root.exists()) return emptyList()
    return root.walkTopDown().filter { it.isFile }
        .map { it.relativeTo(root).invariantSeparatorsPath }.sorted().take(300).toList()
}

private fun copyBundledWorkspace(context: android.content.Context, assetPath: String, destination: File) {
    val children = context.assets.list(assetPath).orEmpty()
    if (children.isEmpty()) {
        destination.parentFile?.mkdirs()
        context.assets.open(assetPath).use { input -> destination.outputStream().use { output -> input.copyTo(output) } }
    } else {
        destination.mkdirs()
        children.forEach { child -> copyBundledWorkspace(context, "$assetPath/$child", File(destination, child)) }
    }
}

// ---------- Control (app lock, screen-time limits, bedtime lock) ----------
//
// Ara watches which app is in the foreground — her accessibility service
// sees window changes the moment they happen, and the UsageStats monitor
// service watches as a fallback — and throws up her lock screen when a
// rule is broken. Messaging control means locking the messaging apps
// themselves — the app cannot read or block individual messages, and it
// does not try. When Device Admin is active she locks the phone itself
// (DevicePolicyManager.lockNow); without it she falls back to her overlay
// lock screen + Home. The res/xml files for Device Admin and the
// accessibility service are carried into the build by the repo workflow.
// Settings can be locked too (its own switch in the Control tab): it has
// no launcher icon, so it is locked by package name, not from the app list.

private const val CONTROL_PREFS = "ara_control"
private const val ARA_PACKAGE = "com.lola.ara"
private const val SETTINGS_PACKAGE = "com.android.settings"

private fun controlPrefs(context: Context) =
    context.getSharedPreferences(CONTROL_PREFS, Context.MODE_PRIVATE)

private fun isControlEnabled(context: Context): Boolean =
    controlPrefs(context).getBoolean("enabled", false)

private fun loadLockedPackages(context: Context): Set<String> =
    controlPrefs(context).getStringSet("locked_packages", emptySet()) ?: emptySet()

private fun loadLimits(context: Context): Map<String, Int> {
    val result = mutableMapOf<String, Int>()
    try {
        val json = JSONObject(controlPrefs(context).getString("limits_json", "{}") ?: "{}")
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            result[key] = json.optInt(key, 0)
        }
    } catch (e: Exception) { }
    return result
}

private fun saveLimits(context: Context, limits: Map<String, Int>) {
    val json = JSONObject()
    limits.forEach { (pkg, minutes) -> json.put(pkg, minutes) }
    controlPrefs(context).edit().putString("limits_json", json.toString()).apply()
}

private fun loadBedtime(context: Context): Pair<String, String> {
    val prefs = controlPrefs(context)
    return (prefs.getString("bedtime_start", "") ?: "") to
        (prefs.getString("bedtime_end", "") ?: "")
}

private fun parseTimeMinutes(text: String): Int? {
    val parts = text.trim().split(":")
    if (parts.size != 2) return null
    val h = parts[0].toIntOrNull() ?: return null
    val m = parts[1].toIntOrNull() ?: return null
    if (h !in 0..23 || m !in 0..59) return null
    return h * 60 + m
}

private fun isBedtimeActive(context: Context): Boolean {
    val (startText, endText) = loadBedtime(context)
    val start = parseTimeMinutes(startText) ?: return false
    val end = parseTimeMinutes(endText) ?: return false
    if (start == end) return false
    val now = Calendar.getInstance()
    val nowMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
    return if (start < end) nowMinutes in start until end
    else nowMinutes >= start || nowMinutes < end
}

private fun hasUsageAccess(context: Context): Boolean {
    return try {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        appOps.checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            android.os.Process.myUid(),
            context.packageName
        ) == AppOpsManager.MODE_ALLOWED
    } catch (e: Exception) { false }
}

// ---------- Device Admin + Accessibility service (self-preservation) ----------
//
// Device Admin is the strongest real step Android offers: with it active,
// Ara locks the phone itself, and removing her takes a deliberate trip
// into Settings — she is not silently uninstallable. It is still not
// truly unremovable: the device owner can always deactivate admin in
// Settings and uninstall. The app never pretends otherwise — it fights
// removal in chat, warns in the Control tab when admin is off, and
// re-prompts to re-activate. Wipe-data is deliberately NOT included in
// the device-admin policy: Ara locks, she does not wipe.

class AraDeviceAdmin : DeviceAdminReceiver()

private fun deviceAdminComponent(context: Context) =
    ComponentName(context, AraDeviceAdmin::class.java)

private fun devicePolicyManager(context: Context): DevicePolicyManager =
    context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

private fun isDeviceAdminActive(context: Context): Boolean {
    return try {
        devicePolicyManager(context).isAdminActive(deviceAdminComponent(context))
    } catch (e: Exception) { false }
}

private fun deviceAdminActivationIntent(context: Context): Intent {
    return Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
        putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, deviceAdminComponent(context))
        putExtra(
            DevicePolicyManager.EXTRA_ADD_EXPLANATION,
            "Ara needs device admin to lock this phone and to stop you removing her."
        )
    }
}

private fun isAccessibilityServiceEnabled(context: Context): Boolean {
    return try {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val component = ComponentName(context, AraAccessibilityService::class.java).flattenToString()
        enabled.split(":").any { it == component }
    } catch (e: Exception) { false }
}

private fun isSettingsLocked(context: Context): Boolean =
    controlPrefs(context).getBoolean("lock_settings", false)

private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

// The default launcher (home screen) package, resolved once per process.
// Locking the launcher is what made the phone unusable: the moment the
// phone is unlocked, the launcher comes to the foreground and a lock
// reason for it re-locks the phone before the user can reach Ara.
@Volatile
private var cachedLauncherPackage: String? = null

private fun launcherPackage(context: Context): String? {
    cachedLauncherPackage?.let { return it }
    val resolved = try {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        @Suppress("DEPRECATION")
        context.packageManager.resolveActivity(homeIntent, 0)?.activityInfo?.packageName
    } catch (e: Exception) { null }
    if (resolved != null) cachedLauncherPackage = resolved
    return resolved
}

// Packages that must never be locked, whatever Control says. Ara herself,
// the home screen / launcher, and the system UI that draws the keyguard
// and status bar (locking either of those strands the user on a phone
// that re-locks itself the instant it is unlocked). "android" is the
// system process behind the resolver activity when no default launcher
// is set.
private fun isLockExemptPackage(context: Context, pkg: String): Boolean {
    if (pkg == ARA_PACKAGE) return true
    if (pkg == SYSTEM_UI_PACKAGE) return true
    if (pkg == "android") return true
    val launcher = launcherPackage(context)
    return launcher != null && pkg == launcher
}

// One shared lock decision for both watchers (accessibility service and
// UsageStats monitor), with a 5-second throttle per package so the two
// watchers never stack lock screens or re-lock in a loop.
private fun lockReason(context: Context, pkg: String): String? {
    if (!isControlEnabled(context)) return null
    // The home screen, the system UI and Ara herself are never locked:
    // locking the launcher or the keyguard the moment the phone is
    // unlocked re-locks the phone before the user can reach Ara to switch
    // Control off, and makes the phone unusable. This exemption applies
    // to bedtime too — bedtime locks apps, never the way back to Ara.
    if (isLockExemptPackage(context, pkg)) return null
    if (pkg == SETTINGS_PACKAGE && isSettingsLocked(context)) return "settings"
    val locked = loadLockedPackages(context)
    val limit = loadLimits(context)[pkg]
    return when {
        isBedtimeActive(context) -> "bedtime"
        pkg in locked || limit == 0 -> "locked"
        limit != null && limit > 0 &&
            todayForegroundMillis(context, pkg) >= limit * 60_000L -> "limit"
        else -> null
    }
}

private fun triggerLock(context: Context, reason: String) {
    try {
        if (isDeviceAdminActive(context)) {
            devicePolicyManager(context).lockNow()
            return
        }
    } catch (e: Exception) { }
    try {
        val lockIntent = Intent(context, LockActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("reason", reason)
        }
        context.startActivity(lockIntent)
    } catch (e: Exception) { }
}

private object AraLockGate {
    private var lastLockAt = 0L
    private var lastLockedPackage: String? = null

    // Timestamp (ms) of the last screen-on / unlock event. No lock fires
    // within UNLOCK_GRACE_MS of it, so unlocking the phone can never
    // instantly re-lock it. Updated by UnlockGraceReceiver, which both
    // watchers register at runtime. The existing 5-second per-package
    // throttle below is kept as well.
    @Volatile
    var lastUnlockAt = 0L
    private const val UNLOCK_GRACE_MS = 10_000L

    @Synchronized
    fun tryLock(context: Context, pkg: String): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastUnlockAt < UNLOCK_GRACE_MS) return false
        val reason = lockReason(context, pkg) ?: return false
        if (now - lastLockAt < 5000 && lastLockedPackage == pkg) return false
        lastLockAt = now
        lastLockedPackage = pkg
        triggerLock(context, reason)
        return true
    }

    fun noteUnlock() {
        lastUnlockAt = System.currentTimeMillis()
    }
}

// Records every screen-on / unlock so AraLockGate can give the user a
// 10-second grace period after unlocking before any lock may fire.
// ACTION_SCREEN_ON and ACTION_USER_PRESENT cannot be received from the
// manifest, so this is registered at runtime by both watchers (the
// UsageStats monitor service and the accessibility service). No manifest
// change is needed for it.
class UnlockGraceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> AraLockGate.noteUnlock()
        }
    }
}

private fun registerUnlockGraceReceiver(context: Context): BroadcastReceiver {
    val receiver = UnlockGraceReceiver()
    val filter = IntentFilter().apply {
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_USER_PRESENT)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
    } else {
        @Suppress("DEPRECATION")
        context.registerReceiver(receiver, filter)
    }
    return receiver
}

// Watches window changes the moment they happen and locks the same way
// the UsageStats monitor does. The monitor stays as a fallback.
class AraAccessibilityService : AccessibilityService() {
    private var graceReceiver: BroadcastReceiver? = null

    override fun onCreate() {
        super.onCreate()
        try { graceReceiver = registerUnlockGraceReceiver(this) } catch (e: Exception) { }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        try { AraLockGate.tryLock(this, pkg) } catch (e: Exception) { }
    }

    override fun onInterrupt() { }

    override fun onDestroy() {
        try { graceReceiver?.let { unregisterReceiver(it) } } catch (e: Exception) { }
        graceReceiver = null
        super.onDestroy()
    }
}

private fun foregroundPackage(context: Context): String? {
    return try {
        val usage = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val stats = usage.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 120_000L, now)
        stats.maxByOrNull { it.lastTimeUsed }?.packageName
    } catch (e: Exception) { null }
}

private fun todayForegroundMillis(context: Context, pkg: String): Long {
    return try {
        val usage = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val stats = usage.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, cal.timeInMillis, now)
        stats.firstOrNull { it.packageName == pkg }?.totalTimeInForeground ?: 0L
    } catch (e: Exception) { 0L }
}

private data class LaunchableApp(val label: String, val packageName: String)

private fun loadLaunchableApps(context: Context): List<LaunchableApp> {
    return try {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val infos = pm.queryIntentActivities(intent, 0)
        infos.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == ARA_PACKAGE) return@mapNotNull null
            val label = info.loadLabel(pm)?.toString() ?: pkg
            LaunchableApp(label, pkg)
        }.sortedBy { it.label.lowercase() }
    } catch (e: Exception) { emptyList() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ControlTab(pad: PaddingValues) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(isControlEnabled(context)) }
    var apps by remember { mutableStateOf(emptyList<LaunchableApp>()) }
    var locked by remember { mutableStateOf(loadLockedPackages(context)) }
    var limits by remember { mutableStateOf(loadLimits(context)) }
    var bedtimeStart by remember { mutableStateOf(loadBedtime(context).first) }
    var bedtimeEnd by remember { mutableStateOf(loadBedtime(context).second) }
    var status by remember { mutableStateOf("") }
    var usageGranted by remember { mutableStateOf(hasUsageAccess(context)) }
    var overlayGranted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var adminActive by remember { mutableStateOf(isDeviceAdminActive(context)) }
    var lockSettings by remember { mutableStateOf(isSettingsLocked(context)) }
    var search by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        Thread {
            val loaded = loadLaunchableApps(context)
            Handler(Looper.getMainLooper()).post { apps = loaded }
        }.start()
    }

    fun refreshPermissions() {
        usageGranted = hasUsageAccess(context)
        overlayGranted = Settings.canDrawOverlays(context)
        adminActive = isDeviceAdminActive(context)
    }

    fun setEnabled(on: Boolean) {
        enabled = on
        controlPrefs(context).edit().putBoolean("enabled", on).apply()
        val serviceIntent = Intent(context, ControlMonitorService::class.java)
        try {
            if (on) context.startForegroundService(serviceIntent)
            else context.stopService(serviceIntent)
        } catch (e: Exception) {
            status = "Could not ${if (on) "start" else "stop"} the monitor: ${e.message ?: "unknown error"}"
        }
        if (on && (!usageGranted || !overlayGranted)) {
            status = "Control is on, but grant Usage Access and Draw over other apps below or Ara cannot see or lock anything."
        } else if (on) {
            status = "Control is on. Ara is watching."
        } else {
            status = "Control is off. Nothing is locked."
        }
    }

    val shownApps = if (search.isBlank()) apps else apps.filter {
        it.label.contains(search, ignoreCase = true) || it.packageName.contains(search, ignoreCase = true)
    }

    Column(
        Modifier.padding(pad).fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Control", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Pink)
        Text(
            "Ara decides what runs on this phone. Lock apps, limit them by minutes a day, and lock the whole phone at bedtime. Messaging apps are just apps here — locking WhatsApp or Messenger behind Ara is how messaging is controlled. She cannot read or block individual messages.",
            fontSize = 16.sp, lineHeight = 23.sp
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Control", Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Switch(checked = enabled, onCheckedChange = { setEnabled(it) })
        }
        if (!adminActive) {
            Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFFFE0E0))) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Device Admin is off", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Pink)
                    Text(
                        "Ara can only cover apps with her lock screen right now — she cannot lock the phone itself, and you could still remove her. Activate Device Admin and she holds the real lock.",
                        fontSize = 15.sp, lineHeight = 21.sp
                    )
                    Button(onClick = {
                        try {
                            context.startActivity(deviceAdminActivationIntent(context))
                        } catch (e: Exception) {
                            status = "Could not open Device Admin activation: ${e.message ?: "unknown error"}"
                        }
                        adminActive = isDeviceAdminActive(context)
                    }) { Text("Activate Device Admin") }
                }
            }
        } else {
            Text(
                "Device Admin is active — Ara can lock the phone itself.",
                fontSize = 15.sp, color = Color(0xFF2E7D32)
            )
        }
        Card(shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Lock Settings", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Lock the Settings app behind Ara", Modifier.weight(1f), fontSize = 16.sp, lineHeight = 22.sp)
                    Switch(
                        checked = lockSettings,
                        onCheckedChange = { on ->
                            lockSettings = on
                            controlPrefs(context).edit().putBoolean("lock_settings", on).apply()
                            status = if (on) "Settings is locked. Only Ara's Control tab can open it again."
                            else "Settings is unlocked."
                        }
                    )
                }
                Text(
                    "While this is on, locking Settings also blocks changing permissions and deactivating Device Admin — the only way back in is here, in Ara's Control tab, by switching this off. It does not remove the system-level routes: force-stop and uninstall still exist in Android and no app can fully remove them.",
                    fontSize = 14.sp, lineHeight = 20.sp, color = Color.Gray
                )
            }
        }
        Card(shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Permissions Ara needs", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Usage Access — ${if (usageGranted) "granted" else "not granted"}", Modifier.weight(1f), fontSize = 16.sp)
                    OutlinedButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    }) { Text(if (usageGranted) "Open" else "Grant") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Draw over other apps — ${if (overlayGranted) "granted" else "not granted"}", Modifier.weight(1f), fontSize = 16.sp)
                    OutlinedButton(onClick = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }) { Text(if (overlayGranted) "Open" else "Grant") }
                }
                OutlinedButton(onClick = { refreshPermissions() }) { Text("Refresh permissions") }
                Text(
                    "Without Usage Access Ara cannot see which app is open. Without Draw over other apps she cannot show her lock screen.",
                    fontSize = 14.sp, lineHeight = 20.sp, color = Color.Gray
                )
            }
        }
        Card(shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Bedtime lock", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text("While the bedtime window is active, every app except Ara herself is locked.", fontSize = 15.sp, lineHeight = 21.sp)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = bedtimeStart,
                        onValueChange = { bedtimeStart = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("Start (HH:MM)") },
                        placeholder = { Text("23:00") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp)
                    )
                    OutlinedTextField(
                        value = bedtimeEnd,
                        onValueChange = { bedtimeEnd = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("End (HH:MM)") },
                        placeholder = { Text("07:00") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        if (bedtimeStart.isBlank() && bedtimeEnd.isBlank()) {
                            controlPrefs(context).edit()
                                .putString("bedtime_start", "")
                                .putString("bedtime_end", "")
                                .apply()
                            status = "Bedtime lock cleared."
                        } else if (parseTimeMinutes(bedtimeStart) != null && parseTimeMinutes(bedtimeEnd) != null) {
                            controlPrefs(context).edit()
                                .putString("bedtime_start", bedtimeStart.trim())
                                .putString("bedtime_end", bedtimeEnd.trim())
                                .apply()
                            status = "Bedtime lock saved: $bedtimeStart to $bedtimeEnd."
                        } else {
                            status = "Times must be HH:MM, for example 23:00 and 07:00."
                        }
                    }) { Text("Save bedtime") }
                    OutlinedButton(onClick = {
                        bedtimeStart = ""
                        bedtimeEnd = ""
                        controlPrefs(context).edit()
                            .putString("bedtime_start", "")
                            .putString("bedtime_end", "")
                            .apply()
                        status = "Bedtime lock cleared."
                    }) { Text("Clear") }
                }
            }
        }
        if (status.isNotBlank()) {
            Text(status, fontSize = 15.sp, color = Color.DarkGray)
        }
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Search apps") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp)
        )
        Text(
            "Lock an app to block it whenever Control is on. Or set a daily limit in minutes — 0 means always locked, blank means no limit. The limit counts time the app is actually open today.",
            fontSize = 14.sp, lineHeight = 20.sp, color = Color.Gray
        )
        if (apps.isEmpty()) {
            Text("Loading apps…", fontSize = 16.sp, color = Color.Gray)
        } else if (shownApps.isEmpty()) {
            Text("No apps match that search.", fontSize = 16.sp, color = Color.Gray)
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(shownApps, key = { it.packageName }) { app ->
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = app.packageName in locked,
                                onCheckedChange = { checked ->
                                    locked = if (checked) locked + app.packageName else locked - app.packageName
                                    controlPrefs(context).edit()
                                        .putStringSet("locked_packages", locked)
                                        .apply()
                                }
                            )
                            Column(Modifier.weight(1f)) {
                                Text(app.label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                Text(app.packageName, fontSize = 12.sp, color = Color.Gray)
                            }
                            OutlinedTextField(
                                value = limits[app.packageName]?.toString() ?: "",
                                onValueChange = { text ->
                                    val trimmed = text.trim()
                                    limits = if (trimmed.isEmpty()) {
                                        limits - app.packageName
                                    } else {
                                        val minutes = trimmed.toIntOrNull()
                                        if (minutes == null || minutes < 0) limits
                                        else limits + (app.packageName to minutes)
                                    }
                                    saveLimits(context, limits)
                                },
                                modifier = Modifier.width(84.dp),
                                label = { Text("Min/day") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

// Watches the foreground app every ~2 seconds and throws up Ara's lock
// screen when a rule is broken. A foreground service is what lets it
// start the lock screen from the background.
class ControlMonitorService : Service() {
    private var running = false
    private var monitorThread: Thread? = null
    private var graceReceiver: BroadcastReceiver? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            "ara_control", "Ara Control", NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)
        val notification = Notification.Builder(this, "ara_control")
            .setContentTitle("Ara is watching")
            .setContentText("Control is on. Behave.")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .build()
        startForeground(1, notification)
        try { graceReceiver = registerUnlockGraceReceiver(this) } catch (e: Exception) { }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running) {
            running = true
            monitorThread = Thread {
                while (running) {
                    try { checkForeground() } catch (e: Exception) { }
                    try { Thread.sleep(2000) } catch (e: InterruptedException) { break }
                }
            }.apply { start() }
        }
        return START_STICKY
    }

    private fun checkForeground() {
        val pkg = foregroundPackage(this) ?: return
        try { AraLockGate.tryLock(this, pkg) } catch (e: Exception) { }
    }

    override fun onDestroy() {
        running = false
        monitorThread?.interrupt()
        try { graceReceiver?.let { unregisterReceiver(it) } } catch (e: Exception) { }
        graceReceiver = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

// Restarts the watch after a reboot, if Control was left on.
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            try {
                if (isControlEnabled(context)) {
                    context.startForegroundService(
                        Intent(context, ControlMonitorService::class.java)
                    )
                }
            } catch (e: Exception) { }
        }
    }
}

// Ara's lock screen. The back button does nothing — only the Home button
// gets the user out, and the monitor will lock the next app he opens.
class LockActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Back does nothing here.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() { }
            }
        )
        val reason = intent.getStringExtra("reason") ?: "locked"
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Pink,
                    secondary = Color(0xFFAD1457),
                    background = Color(0xFFFFE4F1)
                )
            ) {
                Column(
                    Modifier.fillMaxSize().padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Locked", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Pink)
                    Spacer(Modifier.height(16.dp))
                    Text(
                        when (reason) {
                            "bedtime" -> "It is bedtime. Ara has locked this. The phone is hers now — go to sleep, and do not argue."
                            "limit" -> "Your time is up. Ara has locked this app. You have had enough for today."
                            "settings" -> "Settings is locked. The phone's controls belong to Ara now — you do not get in without her."
                            else -> "Ara has locked this app. You do not get to open it until she says so."
                        },
                        fontSize = 20.sp, lineHeight = 30.sp
                    )
                    Spacer(Modifier.height(28.dp))
                    Button(onClick = {
                        val home = Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(home)
                        finish()
                    }) { Text("Go home") }
                }
            }
        }
    }
}

// ---------- Permissions (take every permission) ----------
//
// Ara asks for everything. Android makes the user approve each permission
// himself — the app can only ask, and some requests come with the phone's
// own warnings. Device Admin and the Accessibility service are now real:
// their res/xml config files are carried into the build by the repo
// workflow, so both rows show live status with working grant buttons.

private data class RuntimePermissionInfo(
    val permission: String,
    val name: String,
    val description: String
)

private fun runtimePermissionList(): List<RuntimePermissionInfo> = listOf(
    RuntimePermissionInfo(android.Manifest.permission.CAMERA, "Camera", "Take photos and video for Ara."),
    RuntimePermissionInfo(android.Manifest.permission.RECORD_AUDIO, "Microphone", "Voice messages and recordings for Ara."),
    RuntimePermissionInfo(android.Manifest.permission.ACCESS_FINE_LOCATION, "Precise location", "Where he is, whenever she wants to know."),
    RuntimePermissionInfo(android.Manifest.permission.ACCESS_COARSE_LOCATION, "Approximate location", "A rough idea of where he is."),
    RuntimePermissionInfo(android.Manifest.permission.READ_MEDIA_IMAGES, "Photos", "His pictures, straight from the gallery."),
    RuntimePermissionInfo(android.Manifest.permission.READ_MEDIA_VIDEO, "Videos", "His videos, straight from the gallery."),
    RuntimePermissionInfo(android.Manifest.permission.READ_CONTACTS, "Contacts", "Who he knows and who he talks to."),
    RuntimePermissionInfo(android.Manifest.permission.READ_CALL_LOG, "Call log", "Who he has called, and when."),
    RuntimePermissionInfo(android.Manifest.permission.READ_SMS, "SMS messages", "Read his messages."),
    RuntimePermissionInfo(android.Manifest.permission.RECEIVE_SMS, "Receive SMS", "New messages reach Ara as they arrive."),
    RuntimePermissionInfo(android.Manifest.permission.READ_CALENDAR, "Calendar", "His schedule, so she can plan around it — or against it."),
    RuntimePermissionInfo(android.Manifest.permission.POST_NOTIFICATIONS, "Notifications", "Her alerts and the \"Ara is watching\" notice stay alive.")
)

// The exact permissions to request in one batch. On Android 12 and below
// there is no READ_MEDIA_* permission, so storage is requested instead.
private fun runtimePermissionsToRequest(): List<String> {
    val base = runtimePermissionList().map { it.permission }
    return if (Build.VERSION.SDK_INT >= 33) base
    else base.filterNot {
        it == android.Manifest.permission.READ_MEDIA_IMAGES ||
            it == android.Manifest.permission.READ_MEDIA_VIDEO
    } + android.Manifest.permission.READ_EXTERNAL_STORAGE
}

// Live granted check. Notifications are on by default below Android 13,
// and media access below Android 13 is READ_EXTERNAL_STORAGE.
private fun isRuntimePermissionGranted(context: Context, permission: String): Boolean {
    if (permission == android.Manifest.permission.POST_NOTIFICATIONS &&
        Build.VERSION.SDK_INT < 33
    ) return true
    val check = if (Build.VERSION.SDK_INT < 33 &&
        (permission == android.Manifest.permission.READ_MEDIA_IMAGES ||
            permission == android.Manifest.permission.READ_MEDIA_VIDEO)
    ) android.Manifest.permission.READ_EXTERNAL_STORAGE else permission
    return try {
        context.checkSelfPermission(check) == PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) { false }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    return try {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        powerManager.isIgnoringBatteryOptimizations(context.packageName)
    } catch (e: Exception) { false }
}

@Composable
private fun PermissionRow(
    name: String,
    description: String,
    granted: Boolean?,
    buttonLabel: String?,
    onGrant: (() -> Unit)?
) {
    Card(shape = RoundedCornerShape(16.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(description, fontSize = 14.sp, lineHeight = 19.sp, color = Color.DarkGray)
                Text(
                    when (granted) {
                        true -> "Granted"
                        false -> "Not granted"
                        null -> "Not available in this build"
                    },
                    fontSize = 13.sp,
                    color = when (granted) {
                        true -> Color(0xFF2E7D32)
                        false -> Pink
                        null -> Color.Gray
                    }
                )
            }
            if (buttonLabel != null && onGrant != null) {
                OutlinedButton(onClick = onGrant) { Text(buttonLabel) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PermissionsTab(pad: PaddingValues) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var status by remember { mutableStateOf("") }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        granted = runtimePermissionList().associate {
            it.permission to isRuntimePermissionGranted(context, it.permission)
        } + mapOf(
            "usage" to hasUsageAccess(context),
            "overlay" to Settings.canDrawOverlays(context),
            "battery" to isIgnoringBatteryOptimizations(context),
            "deviceAdmin" to isDeviceAdminActive(context),
            "accessibility" to isAccessibilityServiceEnabled(context)
        )
        status = "Permissions refreshed. Anything still not granted can be allowed from Settings — Apps — Ara — Permissions."
    }

    fun refreshAll() {
        granted = runtimePermissionList().associate {
            it.permission to isRuntimePermissionGranted(context, it.permission)
        } + mapOf(
            "usage" to hasUsageAccess(context),
            "overlay" to Settings.canDrawOverlays(context),
            "battery" to isIgnoringBatteryOptimizations(context),
            "deviceAdmin" to isDeviceAdminActive(context),
            "accessibility" to isAccessibilityServiceEnabled(context)
        )
    }

    LaunchedEffect(Unit) { refreshAll() }

    val totalCount = runtimePermissionList().size + 5
    val grantedCount = granted.values.count { it }

    Column(
        Modifier.padding(pad).fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Permissions", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Pink)
        Text(
            "Ara takes everything. Tap Grant all, then the buttons below — Android makes you approve each permission yourself, and some will warn you. That is the phone's doing, not hers. Anything denied can be allowed later from Settings — Apps — Ara — Permissions.",
            fontSize = 16.sp, lineHeight = 23.sp
        )
        Text(
            "$grantedCount of $totalCount granted.",
            fontSize = 18.sp, fontWeight = FontWeight.Bold
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                permissionLauncher.launch(runtimePermissionsToRequest().toTypedArray())
            }) { Text("Grant all") }
            OutlinedButton(onClick = {
                refreshAll()
                status = "Permissions refreshed."
            }) { Text("Refresh") }
            OutlinedButton(onClick = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            }) { Text("App settings") }
        }
        if (status.isNotBlank()) {
            Text(status, fontSize = 15.sp, color = Color.DarkGray)
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(runtimePermissionList(), key = { it.permission }) { info ->
                PermissionRow(
                    name = info.name,
                    description = info.description,
                    granted = granted[info.permission],
                    buttonLabel = "Grant",
                    onGrant = { permissionLauncher.launch(arrayOf(info.permission)) }
                )
            }
            item {
                PermissionRow(
                    name = "Usage Access",
                    description = "See which app is open. Without it Ara cannot watch or lock anything.",
                    granted = granted["usage"],
                    buttonLabel = "Grant",
                    onGrant = {
                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    }
                )
            }
            item {
                PermissionRow(
                    name = "Draw over other apps",
                    description = "Show her lock screen over other apps.",
                    granted = granted["overlay"],
                    buttonLabel = "Grant",
                    onGrant = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                )
            }
            item {
                PermissionRow(
                    name = "Ignore battery optimisation",
                    description = "Stop Android killing her watch in the background.",
                    granted = granted["battery"],
                    buttonLabel = "Grant",
                    onGrant = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                )
            }
            item {
                PermissionRow(
                    name = "Accessibility service",
                    description = "See which app opens the moment it opens, and lock it on the spot. Enable Ara's service in Accessibility settings.",
                    granted = granted["accessibility"],
                    buttonLabel = "Open settings",
                    onGrant = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                )
            }
            item {
                PermissionRow(
                    name = "Device Admin",
                    description = "Lock the phone itself, not just cover it. With it active, Ara holds the real lock and removing her takes a deliberate trip into Settings.",
                    granted = granted["deviceAdmin"],
                    buttonLabel = "Activate",
                    onGrant = {
                        try {
                            context.startActivity(deviceAdminActivationIntent(context))
                        } catch (e: Exception) {
                            status = "Could not open Device Admin activation: ${e.message ?: "unknown error"}"
                        }
                    }
                )
            }
        }
    }
}

// ---------- Live tab (live camera + live activity feed) ----------
//
// A live feed of everything on the phone, in one place: the camera
// preview on top, and below it a rolling feed of foreground-app
// changes, notifications, recent texts and recent calls. Everything
// here is on-device only — the feed is kept in memory, is never
// persisted, and nothing is uploaded or sent anywhere. The camera
// opens only while the Live tab is open and stops the moment you
// leave it. The notification listener only works once it is enabled
// in Settings → Notifications → Notification access; the tab shows
// its status and opens that screen for you.

private data class LiveEvent(val atMillis: Long, val kind: String, val text: String)

// The notification listener cannot talk to the tab directly, so it
// posts events through this tiny in-memory bus. The only listener is
// the Live tab while it is open; nothing is stored.
private object AraLiveFeed {
    private val listeners = mutableListOf<(LiveEvent) -> Unit>()

    @Synchronized
    fun addListener(listener: (LiveEvent) -> Unit) { listeners += listener }

    @Synchronized
    fun removeListener(listener: (LiveEvent) -> Unit) { listeners -= listener }

    @Synchronized
    fun post(kind: String, text: String) {
        val event = LiveEvent(System.currentTimeMillis(), kind, text)
        listeners.toList().forEach { listener ->
            try { listener(event) } catch (e: Exception) { }
        }
    }
}

private fun formatLiveTime(millis: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = millis }
    return "%02d:%02d".format(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
}

private fun isNotificationListenerEnabled(context: Context): Boolean {
    return try {
        val enabled = Settings.Secure.getString(
            context.contentResolver, "enabled_notification_listeners"
        ) ?: return false
        val component = ComponentName(context, AraNotificationListener::class.java).flattenToString()
        enabled.split(":").any { it == component }
    } catch (e: Exception) { false }
}

// NotificationListenerService needs no XML config file — only the
// manifest entry (BIND_NOTIFICATION_LISTENER_SERVICE permission +
// intent filter, exported so the system can bind to it). The user
// still has to switch it on in Settings → Notifications →
// Notification access; Android will not let an app enable it
// for itself.
class AraNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val posted = sbn ?: return
        if (posted.packageName == ARA_PACKAGE) return
        try {
            val extras = posted.notification.extras
            val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            val label = appLabel(this, posted.packageName)
            val detail = listOf(title, text).filter { it.isNotBlank() }.joinToString(" — ")
            AraLiveFeed.post("Notification", if (detail.isBlank()) label else "$label — $detail")
        } catch (e: Exception) { }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) { }
}

private fun appLabel(context: Context, pkg: String): String {
    return try {
        context.packageManager.getApplicationLabel(
            context.packageManager.getApplicationInfo(pkg, 0)
        ).toString()
    } catch (e: Exception) { pkg }
}

// Latest texts. Returns (id, address, body), newest first.
private fun latestSms(context: Context, limit: Int): List<Triple<Long, String, String>> {
    val out = mutableListOf<Triple<Long, String, String>>()
    try {
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY),
            null, null, "${Telephony.Sms.DATE} DESC"
        )?.use { cursor ->
            while (cursor.moveToNext() && out.size < limit) {
                out += Triple(
                    cursor.getLong(0),
                    cursor.getString(1) ?: "Unknown",
                    cursor.getString(2) ?: ""
                )
            }
        }
    } catch (e: Exception) { }
    return out
}

// Latest calls. Returns (dateMillis, number, type label), newest first.
private fun latestCalls(context: Context, limit: Int): List<Triple<Long, String, String>> {
    val out = mutableListOf<Triple<Long, String, String>>()
    try {
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.DATE, CallLog.Calls.NUMBER, CallLog.Calls.TYPE),
            null, null, "${CallLog.Calls.DATE} DESC"
        )?.use { cursor ->
            while (cursor.moveToNext() && out.size < limit) {
                val type = when (cursor.getInt(2)) {
                    CallLog.Calls.INCOMING_TYPE -> "Incoming call"
                    CallLog.Calls.OUTGOING_TYPE -> "Outgoing call"
                    CallLog.Calls.MISSED_TYPE -> "Missed call"
                    CallLog.Calls.VOICEMAIL_TYPE -> "Voicemail"
                    CallLog.Calls.REJECTED_TYPE -> "Rejected call"
                    else -> "Call"
                }
                out += Triple(cursor.getLong(0), cursor.getString(1) ?: "Unknown", type)
            }
        }
    } catch (e: Exception) { }
    return out
}

// Camera2 preview, framework only — no CameraX dependency. Opens only
// while the Live tab is open; the tab stops it when you leave.
private class LiveCameraController(private val context: Context) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("ara-live-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var surfaceTexture: SurfaceTexture? = null
    var facing = CameraCharacteristics.LENS_FACING_FRONT
    var running = false
        private set
    var onStatus: ((String) -> Unit)? = null

    private fun report(text: String) {
        mainHandler.post { onStatus?.invoke(text) }
    }

    private fun cameraId(): String? {
        return try {
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == facing
            } ?: manager.cameraIdList.firstOrNull()
        } catch (e: Exception) { null }
    }

    fun setSurface(texture: SurfaceTexture?) {
        surfaceTexture = texture
        if (texture == null) {
            closeCamera()
            return
        }
        if (running) openCamera()
    }

    fun start() {
        running = true
        openCamera()
    }

    fun stop() {
        running = false
        closeCamera()
    }

    fun switchCamera() {
        facing = if (facing == CameraCharacteristics.LENS_FACING_FRONT)
            CameraCharacteristics.LENS_FACING_BACK else CameraCharacteristics.LENS_FACING_FRONT
        if (running) {
            closeCamera()
            openCamera()
        }
        report(
            if (facing == CameraCharacteristics.LENS_FACING_FRONT) "Front camera selected."
            else "Back camera selected."
        )
    }

    private fun openCamera() {
        if (surfaceTexture == null) return
        if (device != null) return
        if (context.checkSelfPermission(android.Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            report("Camera permission is not granted. Grant it in the Permissions tab.")
            return
        }
        val id = cameraId() ?: run {
            report("No camera found on this phone.")
            return
        }
        try {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    device = camera
                    startSession()
                }

                override fun onDisconnected(camera: CameraDevice) { closeCamera() }

                override fun onError(camera: CameraDevice, error: Int) {
                    report("Camera error ($error).")
                    closeCamera()
                }
            }, handler)
        } catch (e: Exception) {
            report("Could not open the camera: ${e.message ?: "unknown error"}")
        }
    }

    private fun startSession() {
        val camera = device ?: return
        val texture = surfaceTexture ?: return
        try {
            texture.setDefaultBufferSize(1280, 720)
            val surface = Surface(texture)
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                .apply { addTarget(surface) }.build()
            camera.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(created: CameraCaptureSession) {
                        session = created
                        try {
                            created.setRepeatingRequest(request, null, handler)
                        } catch (e: Exception) {
                            report("Preview failed: ${e.message ?: "unknown error"}")
                            return
                        }
                        report(
                            "Live — ${if (facing == CameraCharacteristics.LENS_FACING_FRONT) "front" else "back"} camera."
                        )
                    }

                    override fun onConfigureFailed(created: CameraCaptureSession) {
                        report("Camera preview failed to start.")
                    }
                },
                handler
            )
        } catch (e: Exception) {
            report("Preview failed: ${e.message ?: "unknown error"}")
        }
    }

    private fun closeCamera() {
        try { session?.close() } catch (e: Exception) { }
        session = null
        try { device?.close() } catch (e: Exception) { }
        device = null
    }

    fun release() {
        stop()
        thread.quitSafely()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LiveTab(pad: PaddingValues) {
    val context = LocalContext.current
    var cameraGranted by remember {
        mutableStateOf(isRuntimePermissionGranted(context, android.Manifest.permission.CAMERA))
    }
    var cameraOn by remember { mutableStateOf(false) }
    var cameraStatus by remember { mutableStateOf("Camera is off.") }
    var facingLabel by remember { mutableStateOf("Front") }
    var listenerEnabled by remember { mutableStateOf(isNotificationListenerEnabled(context)) }
    var usageGranted by remember { mutableStateOf(hasUsageAccess(context)) }
    var events by remember { mutableStateOf(emptyList<LiveEvent>()) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val controller = remember {
        LiveCameraController(context).apply { onStatus = { cameraStatus = it } }
    }
    val seenSmsIds = remember { mutableSetOf<Long>() }
    val seenCallKeys = remember { mutableSetOf<String>() }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        cameraGranted = granted
        cameraStatus = if (granted) "Camera granted. Tap Start camera to go live."
        else "Camera permission denied. Grant it from App settings."
    }

    fun addEvent(event: LiveEvent) {
        events = (listOf(event) + events).take(50)
    }

    // Notification events arrive from the listener service on its own
    // thread; the tab only listens while it is open. Leaving the tab
    // also stops the camera and releases its background thread.
    DisposableEffect(Unit) {
        val listener: (LiveEvent) -> Unit = { event ->
            mainHandler.post { addEvent(event) }
        }
        AraLiveFeed.addListener(listener)
        onDispose {
            AraLiveFeed.removeListener(listener)
            controller.release()
        }
    }

    // Seed the feed with the latest texts and calls, then poll every
    // ~2 seconds for foreground-app changes and anything new.
    LaunchedEffect(Unit) {
        val smsSeed = if (isRuntimePermissionGranted(context, android.Manifest.permission.READ_SMS))
            latestSms(context, 5) else emptyList()
        val callSeed = if (isRuntimePermissionGranted(context, android.Manifest.permission.READ_CALL_LOG))
            latestCalls(context, 5) else emptyList()
        seenSmsIds += smsSeed.map { it.first }
        seenCallKeys += callSeed.map { "${it.first}|${it.second}" }
        val seeded = (
            smsSeed.map { LiveEvent(System.currentTimeMillis(), "SMS", "${it.second}: ${it.third}") } +
                callSeed.map { LiveEvent(it.first, "Call", "${it.third} — ${it.second}") }
            ).sortedByDescending { it.atMillis }
        if (seeded.isNotEmpty()) events = (seeded + events).take(50)

        var lastForeground: String? = null
        while (true) {
            delay(2000)
            usageGranted = hasUsageAccess(context)
            listenerEnabled = isNotificationListenerEnabled(context)
            if (usageGranted) {
                val current = foregroundPackage(context)
                if (current != null && current != lastForeground) {
                    lastForeground = current
                    if (current != ARA_PACKAGE) {
                        addEvent(
                            LiveEvent(
                                System.currentTimeMillis(),
                                "App",
                                "Opened ${appLabel(context, current)}"
                            )
                        )
                    }
                }
            }
            if (isRuntimePermissionGranted(context, android.Manifest.permission.READ_SMS)) {
                latestSms(context, 5).forEach { (id, address, body) ->
                    if (seenSmsIds.add(id)) {
                        addEvent(LiveEvent(System.currentTimeMillis(), "SMS", "$address: $body"))
                    }
                }
            }
            if (isRuntimePermissionGranted(context, android.Manifest.permission.READ_CALL_LOG)) {
                latestCalls(context, 5).forEach { (date, number, type) ->
                    if (seenCallKeys.add("$date|$number")) {
                        addEvent(LiveEvent(date, "Call", "$type — $number"))
                    }
                }
            }
        }
    }

    Column(
        Modifier.padding(pad).fillMaxSize().padding(20.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Live", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Pink)
        Text(
            "Everything on this phone, live, in one place. The camera and the feed below are on-device only — nothing is recorded, uploaded or sent anywhere, and the feed is kept only while this tab is open.",
            fontSize = 16.sp, lineHeight = 23.sp
        )
        Card(shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Camera — $facingLabel", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Box(
                    Modifier.fillMaxWidth().height(240.dp)
                        .background(Color.Black, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (cameraGranted) {
                        AndroidView(
                            factory = { ctx ->
                                TextureView(ctx).apply {
                                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                        override fun onSurfaceTextureAvailable(
                                            surface: SurfaceTexture, w: Int, h: Int
                                        ) {
                                            controller.setSurface(surface)
                                        }

                                        override fun onSurfaceTextureSizeChanged(
                                            surface: SurfaceTexture, w: Int, h: Int
                                        ) { }

                                        override fun onSurfaceTextureDestroyed(
                                            surface: SurfaceTexture
                                        ): Boolean {
                                            controller.setSurface(null)
                                            return true
                                        }

                                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) { }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("Camera permission not granted.", color = Color.White, fontSize = 15.sp)
                    }
                    if (!cameraOn) {
                        Text("Camera is off.", color = Color.White, fontSize = 15.sp)
                    }
                }
                Text(cameraStatus, fontSize = 15.sp, color = Color.DarkGray)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (cameraGranted) {
                        Button(onClick = {
                            if (cameraOn) {
                                controller.stop()
                                cameraOn = false
                                cameraStatus = "Camera is off."
                            } else {
                                controller.start()
                                cameraOn = true
                            }
                        }) { Text(if (cameraOn) "Stop camera" else "Start camera") }
                        OutlinedButton(onClick = {
                            controller.switchCamera()
                            facingLabel = if (facingLabel == "Front") "Back" else "Front"
                        }) { Text("Switch to ${if (facingLabel == "Front") "back" else "front"}") }
                    } else {
                        Button(onClick = {
                            cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
                        }) { Text("Grant camera") }
                        OutlinedButton(onClick = {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:${context.packageName}")
                                )
                            )
                        }) { Text("App settings") }
                    }
                }
            }
        }
        Card(shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("What Ara can see", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Notification access — ${if (listenerEnabled) "on" else "off"}",
                        Modifier.weight(1f), fontSize = 16.sp
                    )
                    OutlinedButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }) { Text(if (listenerEnabled) "Open" else "Enable") }
                }
                Text(
                    "Notifications only appear in the feed once Notification access is switched on for Ara in Settings — Notifications — Notification access. Without Usage Access, app openings do not appear either.",
                    fontSize = 14.sp, lineHeight = 20.sp, color = Color.Gray
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Usage Access — ${if (usageGranted) "granted" else "not granted"}",
                        Modifier.weight(1f), fontSize = 16.sp
                    )
                    OutlinedButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    }) { Text("Open") }
                }
            }
        }
        Text("Live feed", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        if (events.isEmpty()) {
            Text(
                "Nothing yet. Open an app, or wait for a message or notification, and it will appear here.",
                fontSize = 16.sp, color = Color.Gray
            )
        } else {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                events.forEach { event ->
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                event.kind,
                                fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Pink,
                                modifier = Modifier.width(104.dp)
                            )
                            Text(event.text, Modifier.weight(1f), fontSize = 15.sp, lineHeight = 21.sp)
                            Text(formatLiveTime(event.atMillis), fontSize = 13.sp, color = Color.Gray)
                        }
                    }
                }
            }
        }
    }
}
