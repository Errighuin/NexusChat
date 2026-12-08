<div align="center">

<img src="assets/nexuschat-logo.png" alt="NexusChat logo" width="120">

# NexusChat

### A Java-based messaging platform connecting desktop and mobile clients

**Real-time communication · Client-server architecture · Desktop & mobile web**

</div>

---

## 1. Introduction

**NexusChat** is a multi-client messaging platform developed in Java. It was designed to bring users together through a centralized communication system, allowing multiple clients to exchange messages and multimedia content in real time.

The application combines a Java desktop client with a TCP server and a browser-based mobile interface. The server acts as the central hub: clients do not communicate directly with one another. Instead, messages, presence updates and communication events pass through the server, which routes them to the appropriate recipients.

NexusChat goes beyond a basic text chat. It includes private and group conversations, multimedia sharing, audio and video calls, user profiles, persistent conversation history, QR-code access from smartphones and a built-in assistant called **Nexus**.

### Main goals

- Provide real-time communication between multiple connected users.
- Keep the server and client responsibilities separate.
- Support simultaneous connections through multithreading.
- Offer both a desktop application and a mobile browser experience.
- Preserve user profiles and conversations between sessions.
- Include communication tools beyond ordinary text messages.

### Technology overview

| Component | Technology / approach |
|---|---|
| Main application | Java |
| Desktop interface | Java Swing |
| Network communication | TCP sockets |
| Server model | Multithreaded client-server hub |
| Mobile access | Local HTTP/HTTPS web gateway |
| Quick mobile connection | QR code |
| User data | Java serialization |
| Media transfer | Base64 data sent in chunks |
| Voice recognition | Browser speech-recognition engine |
| Speech output | Native operating-system tools |

---

## 2. Installation & Setup

### Requirements

Before running NexusChat, make sure the following requirements are met:

- **Java JDK 11 or later** installed on the computer that runs the server and desktop clients.
- A microphone for voice messages and audio/video calls.
- Microsoft Edge or Google Chrome for the **"Hey Nexus"** voice activation feature and browser-based camera/microphone access.
- `keytool`, included with the JDK, for generating the certificate used by the mobile HTTPS gateway.
- A local network in which the client devices can reach the computer hosting the server.

The server listens on **TCP port 5555**. Make sure that this port is available and that the host computer's firewall allows the required local network connections.

### 2.1 Download the project

Clone the repository:

```bash
git clone <repository-url>
```

Or download the repository as a ZIP file from GitHub and extract it.

Open the project in your preferred Java IDE, or use the IDE already used to develop the application.

### 2.2 Configure the server address

The desktop client must connect to the IP address of the computer running the NexusChat server.

1. Find the local IP address of the computer hosting the server.
2. Check the client's `DEFAULT_HOST` value.
3. If necessary, update it to match the server's local IP address.
4. Keep the server port set to `5555`, unless the server configuration has intentionally been changed.

For example, if the server computer has the local IP address `192.168.1.10`, the client must connect to:

```text
192.168.1.10:5555
```

The example address above must be replaced with the actual address of the server computer.

### 2.3 Start the server

Run the server's main class on the computer that will act as the central hub.

The server runs in console mode and continuously waits for incoming TCP connections. When a client connects, the server creates a dedicated thread to handle that client.

**Start the server before launching any clients.**

### 2.4 Start the desktop client

Run `NexusChatGUI`, the desktop client's main class.

When the login window appears:

1. Enter a nickname.
2. Enter the server address and port.
3. Set or enter your access PIN.
4. Complete the login process.

The server checks the nickname and registers the connected user. Once logged in, the client displays the contacts currently online.

Repeat this process on other computers or client instances to test communication between multiple users.

### 2.5 Connect from a smartphone

NexusChat also provides access through a mobile browser.

1. Start the desktop application and open its login window.
2. Make sure the phone is connected to the same local network as the server computer.
3. Scan the QR code displayed in the login window.
4. Open the generated address in the phone's browser.
5. Complete the login using a nickname.

The web gateway normally uses HTTPS on ports **8443–8449**, with a self-signed certificate. The browser may display a certificate warning; the certificate must be accepted in the local test environment to continue.

If HTTPS is unavailable, the gateway can fall back to HTTP on ports **8080–8089**. In HTTP mode, mobile audio and video calls are unavailable because browsers require a secure context for camera and microphone access.

> **Network note:** Mobile access is intended for devices that can reach the host computer over the local network. Check the host IP address and firewall rules if the QR-code link cannot be opened.

---

## 3. What NexusChat Does

NexusChat is organized around six main areas: connection management, QR-code access, messaging and media, personalization, the Nexus assistant and the local browser bridge.

### 3.1 User connection and authentication

The server accepts multiple TCP connections on port `5555`.

When a client connects, it sends a nickname using the `NICK` protocol command. The server checks whether the nickname is available and responds with the login result.

Each connected user is associated with the socket connection and is added to the active user list. A dedicated thread handles communication with each client, allowing multiple users to exchange messages concurrently.

NexusChat also protects local profile access with a PIN:

- The PIN contains 4–8 digits.
- The PIN is stored as a salted hash rather than as plain text.
- The application compares hashes using `MessageDigest.isEqual`.
- The application closes after three incorrect PIN attempts.

### 3.2 Contacts and real-time messaging

After login, users can see the contacts currently connected to the server.

The contact list is updated when users connect or disconnect. Each contact is identified by their nickname and IP address.

Users can select a contact and start a private conversation. Messages are sent to the server, which identifies the recipient and forwards the message.

The messaging system includes:

- Private conversations.
- Group conversations with members and administrators.
- Live contact search.
- Online and offline contact states.
- Read confirmations and unread-message counters.
- Notifications for incoming messages.
- Replying to, forwarding, editing and deleting messages.
- Archiving, blocking and restoring conversations.
- An outgoing queue for messages waiting to be sent when connectivity returns.

### 3.3 Voice messages and audio/video calls

NexusChat supports voice messages as well as real-time audio and video calls.

**Voice messages**

Users can record a voice message directly from the conversation window. The recording lasts up to eight seconds and is then sent to the selected contact.

**Audio calls**

Users can start an audio call from the conversation interface. The recipient receives an invitation and can accept or reject it. Once accepted, audio is captured from the microphone and exchanged through the server.

**Video calls**

The application also supports video-call invitations and video-frame transmission.

The call system uses separate background threads for media capture and playback, helping prevent communication tasks from blocking the graphical interface.

### 3.4 File and multimedia sharing

Users can send files directly inside conversations using the attachment button.

NexusChat recognizes:

- Images: PNG, JPG, JPEG and BMP.
- Animated GIF files.
- Videos: MP4, MOV, AVI, MKV, WEBM and M4V.
- Audio files.
- Other file types, displayed as downloadable attachments.

**Attachment limit:** 8 MB per file.

For transmission, files are encoded in Base64 and divided into chunks of 30,000 characters. The recipient reconstructs the original file after receiving the chunks.

Images can be previewed and opened in a viewer. Attachments can also be opened or saved locally. Received files and voice messages are stored in the user's profile media directory.

### 3.5 Profiles, groups and personalization

NexusChat includes profile and conversation-management features.

Users can:

- Choose or remove a profile picture.
- View other users' profile pictures.
- Create and manage group conversations.
- Synchronize group members and administrators.
- Receive read confirmations and notifications.
- Change their access PIN after verifying the current one.
- Archive, block or restore conversations.

Profile pictures are resized to 128 pixels and encoded as JPEG before being transmitted to contacts.

### 3.6 QR-code access and mobile web client

The QR-code feature allows users to connect to NexusChat from a smartphone without manually entering the server address.

The application generates a QR code containing the local web address and a random session token.

The mobile web client provides access to:

- Login and contact lists.
- Text conversations.
- File sharing.
- Read confirmations.
- Audio calls and video calls, when HTTPS is available.
- The Nexus assistant.

The web gateway acts as a bridge between the browser and the TCP chat server. It translates browser requests into the same communication protocol used by the Java desktop client.

Each mobile session uses a random token. Requests without a valid token are rejected.

### 3.7 Nexus assistant and "Hey Nexus"

**Nexus** is the built-in assistant that allows users to interact with chat features through written or spoken commands in Italian.

It can answer questions and perform actions such as:

| Example command | Action |
|---|---|
| `chi è online?` | Shows who is connected |
| `messaggi non letti` | Summarizes unread messages |
| `a che server sono connesso?` | Reports the connected server |
| `chiama Marco` | Starts an audio call |
| `videochiama Anna` | Starts a video call |
| `scrivi a Marco ciao a tutti` | Sends a text message |
| `apri chat con Anna` | Opens a conversation |
| `che ore sono` | Tells the current time |
| `calcola 12*(3+4)` | Calculates an expression |
| `tira un dado` | Rolls a die |
| `testa o croce` | Flips a coin |

The assistant can be activated by saying **"Hey Nexus"**, or by using the Nexus interface directly.

Voice recognition uses the browser's speech-recognition engine through Microsoft Edge or Google Chrome. Speech output uses native operating-system tools:

- Windows: `System.Speech` through PowerShell.
- macOS: `say`.
- Linux: `espeak`.

The assistant's chat actions do not require an external AI API.

### 3.8 LocalBridge

`LocalBridge` connects the Java application to browser features running locally on the host computer.

It allows the application to use browser-based microphone and webcam functionality without requiring dedicated Java device drivers.

The bridge listens only on `127.0.0.1` and uses a random token to protect requests.

It is used by features such as voice recognition and local camera/microphone access.

### 3.9 Data persistence

NexusChat saves user data locally using Java serialization.

The data is stored in:

```text
~/.nexuschat/
```

The main stored elements include:

- `profilo_<nickname>.dat`: user profile, PIN hash and salt, profile pictures, settings and conversations.
- `media_<nickname>/`: received and sent attachments and voice recordings.

Conversation data includes messages, timestamps, read states, replies, forwards, attachments and conversation status.

Saving is designed to be robust: data is first written to a temporary file and then replaced atomically. If a save file is corrupted, it is renamed with a `.corrotto` suffix rather than immediately preventing the application from starting.

---

## 4. System Architecture

NexusChat follows a centralized **Client-Server (Hub & Spoke)** architecture.

All communication passes through the server. Desktop and mobile clients do not establish direct messaging connections with one another.

![NexusChat system architecture](assets/nexuschat-architecture.png)

### Main components

| Component | Responsibility |
|---|---|
| Java desktop client | Graphical interface, contacts, conversations, profiles and media |
| TCP server | Accepts connections and routes messages and events |
| WebGateway | Connects mobile browsers to the TCP server |
| LocalBridge | Provides local browser access to microphone and webcam |
| Nexus assistant | Interprets user commands and invokes chat actions |
| Local storage | Preserves profiles, conversations and media |

### Concurrency

The server continuously accepts new connections. Each connected client is handled by a dedicated thread, allowing multiple users to communicate at the same time.

On the client side, network listening, message sending, voice recording and call media processing use background threads or asynchronous execution. This keeps the graphical interface responsive while communication is in progress.

---

## 5. Technical Notes & Limitations

- The server must be reachable over the local network on TCP port `5555`.
- The default server host may need to be changed to match the local network configuration.
- Audio and video call data is transmitted through the text-based server protocol using Base64. This is suitable for local-network testing, but it uses more bandwidth than a dedicated real-time media protocol.
- The "Hey Nexus" feature requires Microsoft Edge or Google Chrome and microphone permission.
- Mobile audio and video calls require HTTPS.
- The mobile HTTPS gateway uses a self-signed certificate, which can trigger a browser warning in a local test environment.

---

## 6. Project Information

**NexusChat** was developed as a collaborative Java client-server project.

**Contributors**
- Errighi
- Burgo
- Imburgia
- Ruggieri

The project combines network programming, multithreading, graphical interfaces, multimedia communication, local web integration and data persistence in a single application.

---

<div align="center">

**NexusChat — Bringing people closer through technology.**

</div>
