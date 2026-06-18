package com.example.myapplication

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.myapplication.ui.theme.MyApplicationTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.*
import java.util.concurrent.TimeUnit

// region WebSocket Manager

enum class ConnectionState {
    DISCONNECTED, CONNECTING, CONNECTED
}

class WebSocketManager {

    private var client: OkHttpClient? = null
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private var serverHost: String = "192.168.1.100"
    private var serverPort: Int = 8080
    private var serverPath: String = "/ws"

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState

    private val _receivedMessages = MutableStateFlow<List<String>>(emptyList())
    val receivedMessages: StateFlow<List<String>> = _receivedMessages

    var onMessageReceived: ((String) -> Unit)? = null

    fun connect(host: String = serverHost, port: Int = serverPort, path: String = serverPath) {
        serverHost = host
        serverPort = port
        serverPath = path

        if (_connectionState.value == ConnectionState.CONNECTING) return

        _connectionState.value = ConnectionState.CONNECTING

        client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // no read timeout for long-lived WS
            .build()

        val url = "ws://$serverHost:$serverPort$serverPath"
        val request = Request.Builder().url(url).build()

        webSocket = client!!.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _connectionState.value = ConnectionState.CONNECTED
                cancelReconnect()
                appendMessage("[系统] 已连接到 $url")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                appendMessage("[收到] $text")
                onMessageReceived?.invoke(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                _connectionState.value = ConnectionState.DISCONNECTED
                appendMessage("[系统] 连接关闭: $reason")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                _connectionState.value = ConnectionState.DISCONNECTED
                appendMessage("[系统] 连接失败: ${t.message}")
                scheduleReconnect()
            }
        })
    }

    fun disconnect() {
        cancelReconnect()
        _connectionState.value = ConnectionState.DISCONNECTED
        webSocket?.close(1000, "用户断开")
        webSocket = null
        client?.dispatcher?.executorService?.shutdown()
        client = null
        appendMessage("[系统] 已断开连接")
    }

    fun sendMessage(text: String): Boolean {
        if (_connectionState.value != ConnectionState.CONNECTED || text.isBlank()) return false
        val sent = webSocket?.send(text) ?: false
        if (sent) {
            appendMessage("[发送] $text")
        }
        return sent
    }

    private fun scheduleReconnect() {
        cancelReconnect()
        reconnectJob = scope.launch {
            delay(3000)
            if (_connectionState.value == ConnectionState.DISCONNECTED) {
                appendMessage("[系统] 正在尝试重新连接...")
                connect(serverHost, serverPort, serverPath)
            }
        }
    }

    private fun cancelReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
    }

    private fun appendMessage(msg: String) {
        _receivedMessages.value = _receivedMessages.value + msg
    }

    fun destroy() {
        disconnect()
        scope.cancel()
    }
}

// endregion

// region MainActivity

class MainActivity : ComponentActivity() {

    private val wsManager = WebSocketManager()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                WebSocketApp(wsManager)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        wsManager.destroy()
    }
}

// endregion

// region Compose UI

@Composable
fun WebSocketApp(manager: WebSocketManager) {
    val connectionState by manager.connectionState.collectAsState()
    val messages by manager.receivedMessages.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    var host by remember { mutableStateOf("192.168.1.100") }
    var port by remember { mutableStateOf("8080") }
    var path by remember { mutableStateOf("/ws") }
    var inputText by remember { mutableStateOf("") }

    // Auto-scroll to bottom when new messages arrive
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
        ) {
            // Connection status
            ConnectionStatusBar(connectionState)

            Spacer(modifier = Modifier.height(12.dp))

            // Server config
            ServerConfigSection(
                host = host,
                port = port,
                path = path,
                onHostChange = { host = it },
                onPortChange = { port = it },
                onPathChange = { path = it },
                connectionState = connectionState
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Connect / Disconnect button
            ConnectButton(
                connectionState = connectionState,
                onConnect = {
                    val portNum = port.toIntOrNull() ?: 8080
                    manager.connect(host, portNum, path)
                },
                onDisconnect = { manager.disconnect() }
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Message log
            Text(
                text = "消息记录",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(8.dp)
            ) {
                items(messages) { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                }
                if (messages.isEmpty()) {
                    item {
                        Text(
                            text = "暂无消息",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Send message input
            MessageInput(
                inputText = inputText,
                onInputChange = { inputText = it },
                onSend = {
                    if (manager.sendMessage(inputText)) {
                        inputText = ""
                    }
                },
                canSend = connectionState == ConnectionState.CONNECTED && inputText.isNotBlank(),
                isConnected = connectionState == ConnectionState.CONNECTED
            )
        }
    }
}

@Composable
fun ConnectionStatusBar(state: ConnectionState) {
    val (color, label) = when (state) {
        ConnectionState.CONNECTED -> Color(0xFF4CAF50) to "已连接"
        ConnectionState.CONNECTING -> Color(0xFFFFC107) to "连接中..."
        ConnectionState.DISCONNECTED -> Color(0xFFF44336) to "未连接"
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Surface(
            shape = RoundedCornerShape(4.dp),
            color = color,
            modifier = Modifier.size(12.dp)
        ) {}
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = color
        )
    }
}

@Composable
fun ServerConfigSection(
    host: String,
    port: String,
    path: String,
    onHostChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onPathChange: (String) -> Unit,
    connectionState: ConnectionState
) {
    val isConnected = connectionState != ConnectionState.DISCONNECTED

    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = host,
                onValueChange = onHostChange,
                label = { Text("服务器地址") },
                singleLine = true,
                enabled = !isConnected,
                modifier = Modifier.weight(2f)
            )
            OutlinedTextField(
                value = port,
                onValueChange = onPortChange,
                label = { Text("端口") },
                singleLine = true,
                enabled = !isConnected,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        OutlinedTextField(
            value = path,
            onValueChange = onPathChange,
            label = { Text("WebSocket 路径") },
            singleLine = true,
            enabled = !isConnected,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun ConnectButton(
    connectionState: ConnectionState,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    Button(
        onClick = {
            when (connectionState) {
                ConnectionState.DISCONNECTED -> onConnect()
                else -> onDisconnect()
            }
        },
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(
            containerColor = when (connectionState) {
                ConnectionState.CONNECTED -> MaterialTheme.colorScheme.error
                ConnectionState.CONNECTING -> MaterialTheme.colorScheme.secondary
                ConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.primary
            }
        )
    ) {
        Text(
            when (connectionState) {
                ConnectionState.DISCONNECTED -> "连接服务器"
                ConnectionState.CONNECTING -> "连接中..."
                ConnectionState.CONNECTED -> "断开连接"
            }
        )
    }
}

@Composable
fun MessageInput(
    inputText: String,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    canSend: Boolean,
    isConnected: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = inputText,
            onValueChange = onInputChange,
            label = { Text("发送消息") },
            singleLine = true,
            modifier = Modifier.weight(1f),
            enabled = isConnected
        )
        Spacer(modifier = Modifier.width(8.dp))
        Button(
            onClick = onSend,
            enabled = canSend,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text("发送")
        }
    }
}

// endregion
