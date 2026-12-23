<<<<<<< HEAD
# Mobile Screen Sharing to Browser (WebRTC)

Live stream your Android device screen directly to any web browser using WebRTC and Node.js.

## 🚀 Features
- **Real-time Streaming:** Low latency screen sharing using WebRTC.
- **Background Capture:** Uses Android Foreground Service for continuous streaming.
- **Universal Receiver:** Any modern browser can view the stream.
- **Signaling Server:** Robust Node.js server using Socket.IO.
- **Modern Tech:** Built with Kotlin, MediaProjection API, and latest WebRTC library.

## 🛠 Technologies
- **Android:** Kotlin, WebRTC (Google/Stream), MediaProjection API, Foreground Service.
- **Server:** Node.js, Express, Socket.IO.
- **Web:** HTML5, CSS3, JavaScript, WebRTC API.

## 📂 Folder Structure
```
ScreenSharingProject/
├── android-app/       # Android Studio Project (Kotlin)
├── server/            # Node.js Signaling Server
├── browser/           # Web Receiver (HTML/JS)
└── README.md
```

## ⚙️ Installation

### 1. Signaling Server
```bash
cd server
npm install
npm start
```
The server will start on `http://localhost:3000`.

### 2. Browser Receiver
- Open `browser/index.html` in any modern web browser (Chrome, Firefox, Edge).
- Enter the Room ID (default: `share-room`) and click **Join Stream**.

### 3. Android App
- Open the `android-app` folder in Android Studio.
- Ensure your phone/emulator can reach the server.
  - If using an emulator, `10.0.2.2:3000` points to your machine's localhost.
  - If using a real device, change `SERVER_URL` in `SocketManager.kt` to your machine's IP address.
- Build and run the app.
- Click **Share Screen** and grant permissions.

## 📝 Future Improvements
- **Audio Support:** Stream system audio along with video.
- **Security:** Add password protection for rooms.
- **Scale:** Integrate TURN servers for NAT traversal in production.
- **Multi-client:** Support multiple viewers for a single stream.

## 📄 License
MIT License
=======
# Mobile-Screen-Sharing-App

A mobile screen sharing application using Android and WebRTC over a local network.
>>>>>>> eadeefdedf0d6b7691d2f84ce181275cb9631be9
