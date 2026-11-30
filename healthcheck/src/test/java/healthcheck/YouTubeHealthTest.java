package healthcheck;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.feed.FeedInfo;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;

/**
 * Live checks of the same calls the app makes. Note: YouTube sometimes blocks cloud/CI IP
 * addresses, so a failure on GitHub isn't always a real breakage; run it at home to confirm.
 */
class YouTubeHealthTest {
    private static final String VIDEO = "https://www.youtube.com/watch?v=jNQXAC9IVRw";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20))
            .build();

    static final class JdkDownloader extends Downloader {
        @Override
        public Response execute(final Request request) throws java.io.IOException {
            final byte[] data = request.dataToSend();
            final HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(request.url()))
                    .timeout(Duration.ofSeconds(30))
                    .method(request.httpMethod(), data == null
                            ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofByteArray(data))
                    .header("User-Agent",
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0");
            for (final Map.Entry<String, List<String>> h : request.headers().entrySet()) {
                for (final String v : h.getValue()) {
                    try {
                        b.setHeader(h.getKey(), v);
                    } catch (final IllegalArgumentException ignored) {
                        // header the JDK client manages itself (e.g. Content-Length)
                    }
                }
            }
            try {
                final HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
                return new Response(r.statusCode(), "", r.headers().map(), r.body(), r.uri().toString());
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException(e);
            }
        }
    }

    @BeforeAll
    static void init() {
        NewPipe.init(new JdkDownloader());
    }

    @Test
    void search() throws Exception {
        final var yt = ServiceList.YouTube;
        final SearchInfo info = SearchInfo.getInfo(yt, yt.getSearchQHFactory().fromQuery("music"));
        assertFalse(info.getRelatedItems().isEmpty(), "search returned nothing");
    }

    @Test
    void streamsAndPlayback() throws Exception {
        final StreamInfo info = StreamInfo.getInfo(ServiceList.YouTube, VIDEO);
        assertFalse(info.getAudioStreams().isEmpty(), "no audio streams");
        final AudioStream audio = info.getAudioStreams().get(0);

        // Fetch the first 64 KB the same way the app does (POST + range parameter).
        final String url = audio.getContent() + "&rn=0&range=0-65535";
        final String ua = YoutubeParsingHelper.isVisionOsStreamingUrl(url)
                ? YoutubeParsingHelper.getVisionOsUserAgent(null)
                : "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0";
        final HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", ua)
                .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[] {0x78, 0}))
                .build();
        final HttpResponse<byte[]> r = HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
        assertTrue(r.statusCode() / 100 == 2, "media request failed: HTTP " + r.statusCode());
        assertTrue(r.body().length > 1000, "media response too small");
    }

    @Test
    void feed() throws Exception {
        final FeedInfo info = FeedInfo.getInfo(ServiceList.YouTube,
                "https://www.youtube.com/channel/UCBR8-60-B28hp2BmDPdntcQ");
        assertFalse(info.getRelatedItems().isEmpty(), "feed empty");
    }
}
