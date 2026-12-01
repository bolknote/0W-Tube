package ru.tubetv.app;

import org.json.JSONObject;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Live check of production VK selection and a small audio byte range; no full videos. */
public final class VkAudioHeaderProbe {
    private static final String REFERER = "https://vkvideo.ru/";
    private static final String OLD_AGENT =
            "Mozilla/5.0 (Linux; Android 11; Android TV) AppleWebKit/537.36";

    public static void main(String[] args) throws Exception {
        String[] ids = args.length == 0 ? new String[]{
                "-230444338_456239408_bb227698dd01b8fd",
                "-214294926_456239573_aee09a3387c8abe0",
                "-224124028_456250671"} : args;
        JSONObject session = post("https://login.vk.com/?act=get_anonym_token", "client_id=52461373");
        String token = session.getJSONObject("data").getString("access_token");
        for (String id : ids) {
            JSONObject root = post("https://api.vk.com/method/video.getByIds?v=5.282&client_id=52461373",
                    "access_token=" + encode(token) + "&videos=" + encode(id) + "&video_fields=files");
            if (root.has("error")) throw new IOException("VK API error "
                    + root.getJSONObject("error").optInt("error_code"));
            JSONObject video = root.getJSONObject("response").getJSONArray("items").getJSONObject(0);
            JSONObject files = video.getJSONObject("files");
            String dash = files.getString("dash_sep");
            String hls = files.getString("hls");
            int legacyStatus = status(dash, OLD_AGENT);
            PlaybackInfo audio = StreamResolver.inspectVkFiles(files,
                    video.optInt("width"), video.optInt("height"), true);
            PlaybackInfo normal = StreamResolver.inspectVkFiles(files,
                    video.optInt("width"), video.optInt("height"), false);
            check(dash.equals(audio.streamUrl) && "application/dash+xml".equals(audio.streamMimeType),
                    "Production audio selection did not choose DASH");
            check(hls.equals(normal.streamUrl) && "application/x-mpegURL".equals(normal.streamMimeType),
                    "Ordinary HLS video selection changed");
            String manifest = get(audio.streamUrl);
            int bytes = audioPrefix(audio.streamUrl, manifest);
            System.out.println(video.optString("title") + ": legacy HTTP " + legacyStatus
                    + "; production audio DASH OK; audio prefix=" + bytes + " bytes; video HLS unchanged");
        }
        System.out.println("PASS videos=" + ids.length);
    }

    private static JSONObject post(String address, String body) throws Exception {
        HttpURLConnection connection = connection(address, VkWebClient.USER_AGENT);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Origin", "https://vkvideo.ru");
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        connection.setFixedLengthStreamingMode(bytes.length);
        try {
            try (java.io.OutputStream output = connection.getOutputStream()) { output.write(bytes); }
            check(connection.getResponseCode() == 200, "VK metadata HTTP " + connection.getResponseCode());
            return new JSONObject(BoundedHttpReader.readText(connection.getInputStream(), BoundedHttpReader.JSON_LIMIT));
        } finally { connection.disconnect(); }
    }

    private static String get(String address) throws Exception {
        HttpURLConnection connection = connection(address, VkWebClient.USER_AGENT);
        try {
            check(connection.getResponseCode() == 200, "Manifest HTTP " + connection.getResponseCode());
            return BoundedHttpReader.readText(connection.getInputStream(), BoundedHttpReader.MANIFEST_LIMIT);
        } finally { connection.disconnect(); }
    }

    private static int status(String address, String userAgent) throws IOException {
        HttpURLConnection connection = connection(address, userAgent);
        try { return connection.getResponseCode(); }
        finally { connection.disconnect(); }
    }

    private static int audioPrefix(String manifestUrl, String manifest) throws Exception {
        DocumentBuilderFactory xml = DocumentBuilderFactory.newInstance();
        xml.setNamespaceAware(true);
        xml.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        xml.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        xml.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        xml.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        NodeList sets = xml.newDocumentBuilder().parse(new InputSource(new StringReader(manifest)))
                .getElementsByTagNameNS("*", "AdaptationSet");
        for (int i = 0; i < sets.getLength(); i++) {
            Element set = (Element) sets.item(i);
            if (!"audio".equals(set.getAttribute("contentType"))
                    && !set.getAttribute("mimeType").startsWith("audio/")) continue;
            NodeList urls = set.getElementsByTagNameNS("*", "BaseURL");
            if (urls.getLength() == 0) continue;
            String address = URI.create(manifestUrl).resolve(urls.item(0).getTextContent().trim()).toString();
            HttpURLConnection connection = connection(address, VkWebClient.USER_AGENT);
            connection.setRequestProperty("Range", "bytes=0-32767");
            try {
                int status = connection.getResponseCode();
                check(status == 200 || status == 206, "Audio HTTP " + status);
                int count = 0;
                byte[] buffer = new byte[8192];
                try (InputStream input = connection.getInputStream()) {
                    while (count < 32768) {
                        int read = input.read(buffer, 0, Math.min(buffer.length, 32768 - count));
                        if (read < 0) break;
                        count += read;
                    }
                }
                check(count > 0, "Empty audio response");
                return count;
            } finally { connection.disconnect(); }
        }
        throw new IOException("Sample has no direct DASH audio BaseURL to check");
    }

    private static HttpURLConnection connection(String address, String userAgent) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(address).toURL().openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setRequestProperty("User-Agent", userAgent);
        connection.setRequestProperty("Referer", REFERER);
        connection.setRequestProperty("Accept", "application/json,text/html,*/*");
        return connection;
    }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    private static void check(boolean condition, String reason) throws IOException {
        if (!condition) throw new IOException(reason);
    }

    private VkAudioHeaderProbe() { }
}
