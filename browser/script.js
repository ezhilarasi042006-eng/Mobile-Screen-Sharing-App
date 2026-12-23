// Change to your machine's IP if not running on the same machine as the server
const socket = io('http://localhost:3000');
const remoteVideo = document.getElementById('remoteVideo');
remoteVideo.onloadedmetadata = () => {
    console.log(
        'Video metadata loaded:',
        remoteVideo.videoWidth,
        'x',
        remoteVideo.videoHeight
    );
};

remoteVideo.onplaying = () => {
    console.log('VIDEO IS PLAYING');
};

remoteVideo.onpause = () => {
    console.log('VIDEO PAUSED');
};

remoteVideo.onerror = (e) => {
    console.error('VIDEO ELEMENT ERROR:', e);
};
const statusDiv = document.getElementById('status');
const joinBtn = document.getElementById('joinBtn');
const roomInput = document.getElementById('roomInput');
const loginScreen = document.getElementById('loginScreen');
const mainScreen = document.getElementById('mainScreen');
const loginPasswordInput = document.getElementById('loginPasswordInput');
const continueBtn = document.getElementById('continueBtn');
const authError = document.getElementById('authError');

let peerConnection;
// Same laptop that runs this signaling server also runs a local TURN relay
// on port 3478 (see server/server.js). Must be the laptop's actual LAN IP
// (NOT "localhost") since the Android phone needs to reach it too - this
// matches the IP already hardcoded in SocketManager.kt. Credentials must
// match server.js.
const config = {
    iceServers: [
        {
            urls: "stun:stun.relay.metered.ca:80"
        },
        {
            urls: "turn:global.relay.metered.ca:80",
            username: "17b7cbdff4f88f7df9f78328",
            credential: "em4oSYqh33RtKvOu"
        },
        {
            urls: "turn:global.relay.metered.ca:80?transport=tcp",
            username: "17b7cbdff4f88f7df9f78328",
            credential: "em4oSYqh33RtKvOu"
        },
        {
            urls: "turn:global.relay.metered.ca:443",
            username: "17b7cbdff4f88f7df9f78328",
            credential: "em4oSYqh33RtKvOu"
        },
        {
            urls: "turns:global.relay.metered.ca:443?transport=tcp",
            username: "17b7cbdff4f88f7df9f78328",
            credential: "em4oSYqh33RtKvOu"
        }
    ]
};

continueBtn.onclick = () => {
    const password = loginPasswordInput.value;
    if (!password) {
        authError.innerText = 'Enter the password';
        return;
    }
    authError.innerText = '';
    continueBtn.disabled = true;
    continueBtn.innerText = 'Checking...';
    socket.emit('browser-auth', { password });
};

socket.on('browser-auth-success', () => {
    console.log('[Browser] Password accepted');
    loginScreen.style.display = 'none';
    mainScreen.style.display = 'block';
});

socket.on('browser-auth-failed', (data) => {
    continueBtn.disabled = false;
    continueBtn.innerText = 'Continue';
    authError.innerText = (data && data.message) || 'Invalid password';
    console.log('[Browser] Password rejected:', data && data.message);
});

joinBtn.onclick = () => {
    const roomId = roomInput.value;
    if (!roomId) return alert('Enter Room ID');

    socket.emit('join-room', { roomId });
    statusDiv.innerText = `Joining room: ${roomId}...`;
    console.log('[Browser] Requesting join for room:', roomId);
};

socket.on('room-auth-success', (data) => {
    statusDiv.innerText = `Joined Room: ${data.roomId} (Waiting for Stream...)`;
    statusDiv.classList.add('connected');
    console.log('[Browser] Room auth success:', data.roomId);
});

socket.on('room-auth-failed', (data) => {
    const msg = (data && data.message) || 'Could not join room';
    statusDiv.innerText = msg;
    statusDiv.classList.remove('connected');
    console.log('[Browser] Room join failed:', msg);
    alert(msg);
});

socket.on('offer', async (data) => {
    console.log('[Browser] Offer received from:', data.senderId);
    statusDiv.innerText = 'Receiving Stream...';

    // Clean up existing connection if any
    if (peerConnection) {
        peerConnection.close();
    }

    peerConnection = new RTCPeerConnection(config);

   peerConnection.onconnectionstatechange = () => {
       console.log('[Browser] Connection state =', peerConnection.connectionState);
   };
   peerConnection.oniceconnectionstatechange = () => {
       console.log('[Browser] ICE state =', peerConnection.iceConnectionState);
   };
   peerConnection.onicegatheringstatechange = () => {
       console.log('[Browser] ICE gathering state =', peerConnection.iceGatheringState);
   };

   peerConnection.ontrack = (event) => {

       console.log("=================================");
       console.log("RECEIVED REMOTE TRACK");
       console.log("Track:", event.track);
       console.log("Track kind:", event.track.kind);
       console.log("Track enabled:", event.track.enabled);
       console.log("Track readyState:", event.track.readyState);
       console.log("Streams:", event.streams);

       const video = document.getElementById("remoteVideo");

       if (!video) {
           console.error("remoteVideo element not found!");
           return;
       }

       const stream = event.streams[0];

       if (!stream) {
           console.error("No remote MediaStream received!");
           return;
       }

       // Don't replace the video source repeatedly
       if (video.srcObject !== stream) {
           console.log("Assigning remote stream to video");
           video.srcObject = stream;
       }

       // Diagnostic only - do NOT gate play() on this. onunmute is a one-shot
       // event and may fire (or already have fired) before this listener is
       // attached, in which case play() would never be called and the video
       // stays stuck at readyState 0 forever.
       event.track.onunmute = () => {
           console.log("Remote video track UNMUTED (diagnostic only)");
       };

       const tryPlay = () => {
           video.play()
               .then(() => console.log("VIDEO PLAY SUCCESS"))
               .catch((error) => {
                   // AbortError here just means an earlier play() got
                   // interrupted by srcObject being reassigned - safe to retry.
                   console.warn("VIDEO PLAY RETRY after:", error.name);
                   setTimeout(tryPlay, 300);
               });
       };

       // Call play() immediately - the <video> is muted+autoplay so this is
       // allowed without a fresh user gesture, and the browser will start
       // decoding as soon as frames actually arrive.
       tryPlay();

       video.onloadedmetadata = () => {
           console.log(
               "VIDEO METADATA LOADED:",
               video.videoWidth,
               "x",
               video.videoHeight
           );
           tryPlay();
       };

       video.oncanplay = () => {
           console.log("VIDEO CAN PLAY");
           tryPlay();
       };

       video.onplaying = () => {
           console.log("VIDEO IS PLAYING:", video.videoWidth, "x", video.videoHeight);
       };
   };

    peerConnection.onicecandidate = (event) => {
        if (event.candidate) {
            const type = event.candidate.type || '?'; // 'host' | 'srflx' | 'relay'
            console.log('[Browser] [ICE] local candidate generated (type=' + type + ')');
            console.log('[Browser] [SIGNAL] ICE candidate sent');
            socket.emit('candidate', {
                roomId: roomInput.value,
                candidate: event.candidate,
                targetId: data.senderId
            });
        }
    };

    try {
        await peerConnection.setRemoteDescription(new RTCSessionDescription(data.sdp));
        console.log('[Browser] Remote description set');
        const answer = await peerConnection.createAnswer();
        await peerConnection.setLocalDescription(answer);
        console.log('[Browser] Answer created');

        socket.emit('answer', {
            roomId: roomInput.value,
            sdp: { type: peerConnection.localDescription.type, sdp: peerConnection.localDescription.sdp },
            targetId: data.senderId
        });
        console.log('[Browser] [SIGNAL] Answer sent');
        startStatsPolling(peerConnection);
    } catch (e) {
        console.error('Error handling offer:', e);
    }
});

// Polls RTCPeerConnection.getStats() every 2s and logs the inbound-rtp video
// stats plus the selected candidate pair, so we can see from real numbers
// whether packets are arriving and whether they're being decoded into frames.
let statsIntervalId = null;
function startStatsPolling(pc) {
    if (statsIntervalId) clearInterval(statsIntervalId);
    statsIntervalId = setInterval(async () => {
        if (!pc || pc.connectionState === 'closed') {
            clearInterval(statsIntervalId);
            return;
        }
        const report = await pc.getStats();
        report.forEach((stat) => {
            if (stat.type === 'inbound-rtp' && stat.kind === 'video') {
                console.log(
                    `[RTP] INBOUND VIDEO -> packetsReceived=${stat.packetsReceived} ` +
                    `bytesReceived=${stat.bytesReceived} ` +
                    `framesReceived=${stat.framesReceived} ` +
                    `framesDecoded=${stat.framesDecoded} ` +
                    `frameWidth=${stat.frameWidth} frameHeight=${stat.frameHeight} ` +
                    `codecId=${stat.codecId}`
                );
            }
            if (stat.type === 'candidate-pair') {
                const localCand = report.get(stat.localCandidateId);
                const remoteCand = report.get(stat.remoteCandidateId);
                console.log(
                    `[ICE] CANDIDATE PAIR -> state=${stat.state} ` +
                    `local=${localCand ? localCand.candidateType : '?'} ` +
                    `remote=${remoteCand ? remoteCand.candidateType : '?'} ` +
                    `bytesReceived=${stat.bytesReceived} ` +
                    `requestsReceived=${stat.requestsReceived} responsesReceived=${stat.responsesReceived}`
                );
            }
        });
        console.log(
            `readyState=${remoteVideo.readyState} videoWidth=${remoteVideo.videoWidth} ` +
            `videoHeight=${remoteVideo.videoHeight} paused=${remoteVideo.paused}`
        );
    }, 2000);
}

socket.on('candidate', async (data) => {
    try {
        if (peerConnection) {
            console.log('Adding ICE candidate from app');
            await peerConnection.addIceCandidate(new RTCIceCandidate(data.candidate));
        }
    } catch (e) {
        console.error('Error adding candidate:', e);
    }
});

socket.on('connect', () => {
    console.log('Connected to signaling server');
});

socket.on('disconnect', () => {
    console.log('Disconnected from signaling server');
    statusDiv.innerText = 'Disconnected';
    statusDiv.classList.remove('connected');
});
