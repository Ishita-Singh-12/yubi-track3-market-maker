package mm;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.zip.ZipInputStream;

/**
 * Downloads the first N minutes of one day of Binance USD-M futures data (bookTicker = real best bid/ask,
 * trades = real prints) from data.binance.vision and stores compact CSVs under data/.
 * Data licence: CC BY-NC-SA 4.0 (see README). The data is NOT committed to this repository.
 *
 * usage: java mm.Fetch SYMBOL YYYY-MM-DD MINUTES [outDir]
 */
public final class Fetch {
    static final String BASE = "https://data.binance.vision/data/futures/um/daily/";

    public static void main(String[] a) throws IOException {
        String sym = a[0], date = a[1];
        int minutes = Integer.parseInt(a[2]);
        Path out = Paths.get(a.length > 3 ? a[3] : "data");
        Files.createDirectories(out);
        long start = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toEpochSecond() * 1000L;
        long end = start + minutes * 60_000L;
        int seconds = minutes * 60;

        // best bid/ask: keep the last update of each second (state at the END of that second), carry forward gaps
        String[] snaps = new String[seconds];
        long[] lastSeen = new long[1];
        stream(BASE + "bookTicker/" + sym + "/" + sym + "-bookTicker-" + date + ".zip", 400_000_000L, line -> {
            String[] f = line.split(",");
            if (f.length < 6 || !Character.isDigit(f[0].charAt(0))) return true;
            long t = Long.parseLong(f[5]);
            if (t >= end) return false;
            if (t < start) return true;
            int sec = (int) ((t - start) / 1000);
            snaps[sec] = f[1] + "," + f[2] + "," + f[3] + "," + f[4];
            lastSeen[0] = t;
            return true;
        });
        try (BufferedWriter w = Files.newBufferedWriter(out.resolve(sym + "-" + date + ".book.csv"), StandardCharsets.UTF_8)) {
            w.write("sec,bid,bidqty,ask,askqty\n");
            String prev = null;
            int written = 0;
            for (int i = 0; i < seconds; i++) {
                if (snaps[i] != null) prev = snaps[i];
                if (prev == null) continue;
                w.write(i + "," + prev + "\n");
                written++;
            }
            System.out.println("book seconds written: " + written + " of " + seconds);
        }
        int[] n = new int[1];
        try (BufferedWriter w = Files.newBufferedWriter(out.resolve(sym + "-" + date + ".trades.csv"), StandardCharsets.UTF_8)) {
            w.write("ms,price,qty,buyer_is_maker\n");
            stream(BASE + "trades/" + sym + "/" + sym + "-trades-" + date + ".zip", 100_000_000L, line -> {
                String[] f = line.split(",");
                if (f.length < 6 || !Character.isDigit(f[0].charAt(0))) return true;
                long t = Long.parseLong(f[4]);
                if (t >= end) return false;
                if (t < start) return true;
                try { w.write((t - start) + "," + f[1] + "," + f[2] + "," + f[5] + "\n"); } catch (IOException e) { throw new RuntimeException(e); }
                n[0]++;
                return true;
            });
        }
        System.out.println("trades written: " + n[0] + " (" + sym + " " + date + ", first " + minutes + " min UTC)");
    }

    interface LineHandler { boolean accept(String line); }

    /** Streams the first zip entry over HTTP (range request), handing each line to the handler until it returns false. */
    static void stream(String url, long maxBytes, LineHandler h) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("Range", "bytes=0-" + maxBytes);
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        int code = c.getResponseCode();
        if (code != 200 && code != 206) throw new IOException("HTTP " + code + " for " + url);
        try (InputStream in = c.getInputStream(); ZipInputStream zis = new ZipInputStream(in)) {
            if (zis.getNextEntry() == null) throw new IOException("empty zip");
            BufferedReader r = new BufferedReader(new InputStreamReader(zis, StandardCharsets.UTF_8), 1 << 16);
            String line;
            try {
                while ((line = r.readLine()) != null) if (!h.accept(line)) break;
            } catch (IOException truncated) {
                // the range ended mid-file: keep what was read
            }
        } finally {
            c.disconnect();
        }
    }

    private Fetch() { }
}
