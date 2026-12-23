const express = require('express');
const http = require('http');
const { Server } = require('socket.io');
const cors = require('cors');
const path = require('path');

const app = express();
app.use(cors());
app.use(express.static(path.join(__dirname, "../browser")));

const server = http.createServer(app);
const io = new Server(server, {
    cors: { origin: "*", methods: ["GET", "POST"] },
    allowEIO3: true
});

const PORT = 3000;

// Room password protection. Set this before starting the server:
//   PowerShell:  $env:ROOM_PASSWORD="YourSecurePassword"
//                node server.js
// The password is verified here, server-side, and is never sent to or
// stored in the APK or the browser JS - clients only ever send what the
// user typed, which is checked against this value.
const DEV_FALLBACK_PASSWORD = "dev-only-change-me";
const ROOM_PASSWORD = process.env.ROOM_PASSWORD || DEV_FALLBACK_PASSWORD;

console.log('Room password protection enabled');
if (!process.env.ROOM_PASSWORD) {
    console.warn('WARNING: ROOM_PASSWORD environment variable is not set.');
    console.warn('Using an insecure DEVELOPMENT-ONLY fallback password - do not share this server/APK like this.');
    console.warn('Set a real password with (PowerShell): $env:ROOM_PASSWORD="YourSecurePassword123"');
}

// socket.id -> roomId, only present once that socket is authorized for that
// room (either as the trusted Android host, or as a browser that passed the
// password gate below). Checked before forwarding any offer/answer/
// candidate so unauthorized sockets can't participate in signaling.
const authenticatedRooms = new Map();

// Browser sockets that have passed the password gate, but haven't
// necessarily joined a room yet. Separate from authenticatedRooms because
// the browser now authenticates with a password FIRST (a standalone login
// screen), then separately picks/joins a Room ID afterward.
const passwordAuthenticatedSockets = new Set();

function isAuthorizedForRoom(socket, roomId) {
    return !!roomId && authenticatedRooms.get(socket.id) === roomId;
}

io.on('connection', (socket) => {
    console.log(`[${new Date().toLocaleTimeString()}] Client connected: ${socket.id}`);

    // Catch-all for debugging
    socket.onAny((event, ...args) => {
        console.log(`[${new Date().toLocaleTimeString()}] Event Received: "${event}" from ${socket.id}`);
    });

    // Browser-only password gate. No roomId here on purpose - this just
    // proves the browser knows ROOM_PASSWORD; which room to join is a
    // separate step (see 'join-room' below).
    socket.on('browser-auth', (data) => {
        const password = data && data.password;
        if (password !== ROOM_PASSWORD) {
            console.log(`[AUTH] failed browser password attempt from ${socket.id}`);
            socket.emit('browser-auth-failed', { message: 'Invalid password' });
            return;
        }
        passwordAuthenticatedSockets.add(socket.id);
        console.log(`[AUTH] ${socket.id} passed browser password gate`);
        socket.emit('browser-auth-success');
    });

    // Android (host) join - no password required. The Android app is the
    // trusted device physically running the capture; only a browser viewer
    // needs the password gate above.
    socket.on('host-join', (data) => {
        const roomId = data && data.roomId;
        if (!roomId) {
            socket.emit('room-auth-failed', { message: 'Missing room ID' });
            return;
        }
        authenticatedRooms.set(socket.id, roomId);
        socket.join(roomId);
        console.log(`[AUTH] ${socket.id} joined as HOST for room: ${roomId}`);
        socket.emit('room-auth-success', { roomId });
    });

    // Browser room join - only allowed after 'browser-auth' succeeded above.
    socket.on('join-room', (data) => {
        const roomId = data && (typeof data === 'string' ? data : data.roomId);

        if (!passwordAuthenticatedSockets.has(socket.id)) {
            console.log(`[AUTH] rejected join-room from unauthenticated browser ${socket.id}`);
            socket.emit('room-auth-failed', { message: 'Not authenticated' });
            return;
        }
        if (!roomId) {
            socket.emit('room-auth-failed', { message: 'Missing room ID' });
            return;
        }

        authenticatedRooms.set(socket.id, roomId);
        socket.join(roomId);
        console.log(`[AUTH] ${socket.id} (browser) joined room: ${roomId}`);
        socket.emit('room-auth-success', { roomId });
    });

    socket.on('offer', (data) => {
        const roomId = data.roomId || "share-room";
        if (!isAuthorizedForRoom(socket, roomId)) {
            console.log(`[AUTH] rejected unauthorized offer from ${socket.id} for room ${roomId}`);
            return;
        }
        console.log(`[SIGNAL] offer: ${socket.id} -> room:${roomId}`);
        socket.to(roomId).emit('offer', {
            sdp: data.sdp,
            senderId: socket.id
        });
    });

    socket.on('answer', (data) => {
        const roomId = data.roomId || "share-room";
        if (!isAuthorizedForRoom(socket, roomId)) {
            console.log(`[AUTH] rejected unauthorized answer from ${socket.id} for room ${roomId}`);
            return;
        }
        console.log(`[SIGNAL] answer: ${socket.id} -> target:${data.targetId}`);
        io.to(data.targetId).emit('answer', {
            sdp: data.sdp,
            senderId: socket.id
        });
    });

    socket.on('candidate', (data) => {
        const targetId = data.targetId;
        const roomId = data.roomId || "share-room";
        if (!isAuthorizedForRoom(socket, roomId)) {
            console.log(`[AUTH] rejected unauthorized candidate from ${socket.id} for room ${roomId}`);
            return;
        }
        if (targetId) {
            console.log(`[SIGNAL] candidate: ${socket.id} -> target:${targetId}`);
            io.to(targetId).emit('candidate', {
                candidate: data.candidate,
                senderId: socket.id
            });
        } else {
            console.log(`[SIGNAL] candidate: ${socket.id} -> room:${roomId} (broadcast)`);
            socket.to(roomId).emit('candidate', {
                candidate: data.candidate,
                senderId: socket.id
            });
        }
    });

    socket.on('disconnect', (reason) => {
        authenticatedRooms.delete(socket.id);
        passwordAuthenticatedSockets.delete(socket.id);
        console.log(`[${new Date().toLocaleTimeString()}] Client disconnected: ${socket.id} (${reason})`);
    });
});

server.listen(PORT, '0.0.0.0', () => {
    console.log(`Signaling Server running on http://localhost:${PORT}`);
});