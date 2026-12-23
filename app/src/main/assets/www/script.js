// Signaling now goes over a plain WebSocket to THIS SAME phone/server that
// served this page (no Socket.IO, no laptop, no separate signaling host).
// location.host already contains the correct LAN IP:port the browser used
// to load this page (e.g. "192.168.0.102:2222") - never hardcoded.
const wsProtocol = location.protocol === 'https:' ? 'wss' : 'ws';
const socket = new WebSocket(`${wsProtocol}://${location.host}/ws`);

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
let wsReady = false;
const pendingSends = [];

// Same Metered TURN/STUN configuration as before - unrelated to the local
// web server. The local server (this phone, port 2222) hosts the page and
// signaling; TURN is only used for WebRTC media relay if a direct/local
// path can't be established.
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

function send(type, payload) {
    const message = JSON.stringify({ type, ...payload });
    if (wsReady) {
        socket.send(message);
    } else {
        // Continue button can be tapped before the WebSocket finishes
        // connecting; queue and flush on open instead of dropping it.
        pendingSends.push(message);
    }
}

socket.onopen = () => {
    console.log('Connected to local signaling server');
    wsReady = true;
    while (pendingSends.length) {
        socket.send(pendingSends.shift());
    }
};

socket.onclose = () => {
    console.log('Disconnected from local signaling server');
    wsReady = false;
    // If a 'browser-auth' attempt was in flight when the connection
    // dropped, don't leave the button stuck on "Checking..." forever -
    // surface it so the user knows to retry instead of waiting forever.
    if (continueBtn.disabled) {
        continueBtn.disabled = false;
        continueBtn.innerText = 'Continue';
        authError.innerText = 'Lost connection to server. Please try again.';
    }
    statusDiv.innerText = 'Disconnected';
    statusDiv.classList.remove('connected');
};

socket.onerror = (e) => {
    console.error('WebSocket error:', e);
    if (continueBtn.disabled) {
        continueBtn.disabled = false;
        continueBtn.innerText = 'Continue';
        authError.innerText = 'Connection error. Please try again.';
    }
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
    send('browser-auth', { password });
};

joinBtn.onclick = () => {
    const roomId = roomInput.value;
    if (!roomId) return alert('Enter Room ID');

    send('join-room', { roomId });
    statusDiv.innerText = `Joining room: ${roomId}...`;
    console.log('[Browser] Requesting join for room:', roomId);
};

socket.onmessage = async (event) => {
    let data;
    try {
        data = JSON.parse(event.data);
    } catch (e) {
        console.error('Failed to parse message from server:', event.data);
        return;
    }

    switch (data.type) {
        case 'browser-auth-success':
            console.log('[Browser] Password accepted');
            loginScreen.style.display = 'none';
            mainScreen.style.display = 'block';
            break;

        case 'browser-auth-failed':
            continueBtn.disabled = false;
            continueBtn.innerText = 'Continue';
            authError.innerText = data.message || 'Invalid password';
            console.log('[Browser] Password rejected:', data.message);
            break;

        case 'room-auth-success':
            statusDiv.innerText = `Joined Room: ${data.roomId} (Waiting for Stream...)`;
            statusDiv.classList.add('connected');
            console.log('[Browser] Room auth success:', data.roomId);
            break;

        case 'room-auth-failed': {
            const msg = data.message || 'Could not join room';
            statusDiv.innerText = msg;
            statusDiv.classList.remove('connected');
            console.log('[Browser] Room join failed:', msg);
            alert(msg);
            break;
        }

        case 'offer':
            await handleOffer(data);
            break;

        case 'candidate':
            await handleCandidate(data);
            break;

        default:
            console.log('[Browser] Unknown message type:', data.type);
    }
};

async function handleOffer(data) {
    console.log('[Browser] Offer received');
    statusDiv.innerText = 'Negotiating connection...';

    // Clean up existing connection if any
    if (peerConnection) {
        peerConnection.close();
    }

    peerConnection = new RTCPeerConnection(config);

    peerConnection.onconnectionstatechange = () => {
        console.log('[Browser] Connection state =', peerConnection.connectionState);
        // Drive the visible status text from the ACTUAL connection state,
        // rather than assuming "connected" the moment an offer arrives -
        // that's what was making the UI say "Receiving Stream..." even
        // when ICE never actually completed.
        switch (peerConnection.connectionState) {
            case 'connected':
                statusDiv.innerText = 'Connected - Receiving Stream';
                statusDiv.classList.add('connected');
                break;
            case 'disconnected':
                statusDiv.innerText = 'Connection lost - waiting to reconnect...';
                statusDiv.classList.remove('connected');
                break;
            case 'failed':
                statusDiv.innerText = 'Connection failed (check network/TURN)';
                statusDiv.classList.remove('connected');
                break;
            case 'closed':
                statusDiv.innerText = 'Connection closed';
                statusDiv.classList.remove('connected');
                break;
        }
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
            send('candidate', {
                roomId: roomInput.value,
                candidate: event.candidate
            });
        }
    };

    try {
        await peerConnection.setRemoteDescription(new RTCSessionDescription(data.sdp));
        console.log('[Browser] Remote description set');
        const answer = await peerConnection.createAnswer();
        await peerConnection.setLocalDescription(answer);
        console.log('[Browser] Answer created');

        send('answer', {
            roomId: roomInput.value,
            sdp: { type: peerConnection.localDescription.type, sdp: peerConnection.localDescription.sdp }
        });
        console.log('[Browser] [SIGNAL] Answer sent');
        startStatsPolling(peerConnection);
    } catch (e) {
        console.error('Error handling offer:', e);
    }
}

async function handleCandidate(data) {
    try {
        if (peerConnection) {
            console.log('Adding ICE candidate from app');
            await peerConnection.addIceCandidate(new RTCIceCandidate(data.candidate));
        }
    } catch (e) {
        console.error('Error adding candidate:', e);
    }
}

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