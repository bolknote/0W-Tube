package ru.tubetv.app;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Model a VK CDN that rejects probes made with a different playback client. */
public final class VkStreamHeadersTest {
    private final List<Map<String, String>> requests = new ArrayList<>();
    private final AtomicReference<Throwable> serverError = new AtomicReference<>();
    private ServerSocket server;
    private Thread worker;
    private String base;
    private volatile int dashStatus = 200;

    @Before public void setUp() throws Exception {
        server = new ServerSocket();
        server.bind(new InetSocketAddress("127.0.0.1", 0));
        base = "http://127.0.0.1:" + server.getLocalPort();
        worker = new Thread(this::serve, "vk-test-http");
        worker.setDaemon(true);
        worker.start();
    }

    @After public void tearDown() throws Exception {
        if (server != null) server.close();
        if (worker != null) worker.join(2000);
        assertNull(serverError.get());
    }

    @Test public void audioModeSelectsDashWithThePlaybackUserAgent() throws Exception {
        JSONObject files = new JSONObject().put("dash_sep", base + "/master.mpd")
                .put("hls", base + "/master.m3u8").put("mp4_144", base + "/low.mp4");
        PlaybackInfo info = StreamResolver.inspectVkFiles(files, 1920, 1080, true);
        assertEquals(base + "/master.mpd", info.streamUrl);
        assertEquals("application/dash+xml", info.streamMimeType);
        assertMediaRequests(1);
    }

    @Test public void audioModeSelectsTheSeparateHlsRendition() throws Exception {
        JSONObject files = new JSONObject().put("hls", base + "/master.m3u8");
        PlaybackInfo info = StreamResolver.inspectVkFiles(files, 1920, 1080, true);
        assertEquals(base + "/sound.m3u8", info.streamUrl);
        assertEquals("application/x-mpegURL", info.streamMimeType);
        assertMediaRequests(1);
    }

    @Test public void unavailableDashStillFallsBackToHlsAudioWithPlaybackHeaders() throws Exception {
        dashStatus = 503;
        JSONObject files = new JSONObject().put("dash_sep", base + "/master.mpd")
                .put("hls", base + "/master.m3u8");
        PlaybackInfo info = StreamResolver.inspectVkFiles(files, 1920, 1080, true);
        assertEquals(base + "/sound.m3u8", info.streamUrl);
        assertMediaRequests(2);
    }

    @Test public void videoModeKeepsHlsAndDoesNotMakeAudioProbeRequests() throws Exception {
        JSONObject files = new JSONObject().put("dash_sep", base + "/master.mpd")
                .put("hls", base + "/master.m3u8");
        PlaybackInfo info = StreamResolver.inspectVkFiles(files, 1920, 1080, false);
        assertEquals(base + "/master.m3u8", info.streamUrl);
        assertEquals("application/x-mpegURL", info.streamMimeType);
        assertMediaRequests(0);
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(2000);
                BufferedReader input = new BufferedReader(new InputStreamReader(
                        socket.getInputStream(), StandardCharsets.ISO_8859_1));
                String request = input.readLine();
                if (request == null) continue;
                Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                String line;
                while ((line = input.readLine()) != null && !line.isEmpty()) {
                    int colon = line.indexOf(':');
                    if (colon > 0) headers.put(line.substring(0, colon), line.substring(colon + 1).trim());
                }
                synchronized (requests) { requests.add(headers); }
                boolean dash = request.startsWith("GET /master.mpd ");
                boolean playbackClient = VkWebClient.USER_AGENT.equals(headers.get("User-Agent"))
                        && "https://vkvideo.ru/".equals(headers.get("Referer"));
                int status = playbackClient ? (dash ? dashStatus : 200) : 400;
                String manifest = dash ? "<MPD><Period><AdaptationSet contentType=\"audio\"/></Period></MPD>"
                        : "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",DEFAULT=YES,URI=\"sound.m3u8\"\n";
                byte[] body = manifest.getBytes(StandardCharsets.UTF_8);
                String response = "HTTP/1.1 " + status + " Test\r\nContent-Length: " + body.length
                        + "\r\nConnection: close\r\n\r\n";
                socket.getOutputStream().write(response.getBytes(StandardCharsets.ISO_8859_1));
                socket.getOutputStream().write(body);
            } catch (IOException error) {
                if (!server.isClosed()) serverError.compareAndSet(null, error);
                return;
            }
        }
    }

    private void assertMediaRequests(int count) {
        synchronized (requests) {
            assertEquals(count, requests.size());
            for (Map<String, String> headers : requests) {
                assertEquals(VkWebClient.USER_AGENT, headers.get("User-Agent"));
                assertEquals("https://vkvideo.ru/", headers.get("Referer"));
            }
        }
    }
}
