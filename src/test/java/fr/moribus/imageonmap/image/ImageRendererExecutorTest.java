/*
 * Copyright or © or Copr. Moribus (2013)
 * Copyright or © or Copr. ProkopyL <prokopylmc@gmail.com> (2015)
 * Copyright or © or Copr. Amaury Carrade <amaury@carrade.eu> (2016 – 2021)
 * Copyright or © or Copr. Vlammar <valentin.jabre@gmail.com> (2019 – 2021)
 *
 * This software is a computer program whose purpose is to allow insertion of
 * custom images in a Minecraft world.
 *
 * This software is governed by the CeCILL license under French law and
 * abiding by the rules of distribution of free software.  You can  use,
 * modify and/ or redistribute the software under the terms of the CeCILL
 * license as circulated by CEA, CNRS and INRIA at the following URL
 * "http://www.cecill.info".
 *
 * As a counterpart to the access to the source code and  rights to copy,
 * modify and redistribute granted by the license, users are provided only
 * with a limited warranty  and the software's author,  the holder of the
 * economic rights,  and the successive licensors  have only  limited
 * liability.
 *
 * In this respect, the user's attention is drawn to the risks associated
 * with loading,  using,  modifying and/or developing or reproducing the
 * software by the user in light of its specific status of free software,
 * that may mean  that it is complicated to manipulate,  and  that  also
 * therefore means  that it is reserved for developers  and  experienced
 * professionals having in-depth computer knowledge. Users are therefore
 * encouraged to load and test the software's suitability as regards their
 * requirements in conditions enabling the security of their systems and/or
 * data to be ensured and,  more generally, to use and operate it in the
 * same conditions as regards security.
 *
 * The fact that you are presently reading this means that you have had
 * knowledge of the CeCILL license and that you accept its terms.
 */

package fr.moribus.imageonmap.image;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.security.KeyStore;
import javax.imageio.ImageIO;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ImageRendererExecutorTest {
    private static final char[] PASSWORD = "password".toCharArray();

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private SSLSocketFactory defaultSocketFactory;
    private HttpServer http;
    private HttpsServer https;

    @Before
    public void startServers() throws Exception {
        final SSLContext sslContext = createSelfSignedContext();
        defaultSocketFactory = HttpsURLConnection.getDefaultSSLSocketFactory();
        HttpsURLConnection.setDefaultSSLSocketFactory(sslContext.getSocketFactory());

        final InetSocketAddress anyPort = new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0);
        http = HttpServer.create(anyPort, 0);
        https = HttpsServer.create(anyPort, 0);
        https.setHttpsConfigurator(new HttpsConfigurator(sslContext));

        for (HttpServer server : new HttpServer[] {http, https}) {
            server.createContext("/image.png", exchange -> {
                exchange.sendResponseHeaders(200, 0);
                ImageIO.write(new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB), "png", exchange.getResponseBody());
                exchange.close();
            });
            server.start();
        }
    }

    @After
    public void stopServers() {
        HttpsURLConnection.setDefaultSSLSocketFactory(defaultSocketFactory);
        http.stop(0);
        https.stop(0);
    }

    @Test
    public void followsRedirectFromHttpToHttps() throws Exception {
        redirect(http, 301, urlOf(https, "/image.png"));
        assertImageIsServedFrom(urlOf(http, "/redirect"));
    }

    @Test
    public void followsRedirectFromHttpsToHttp() throws Exception {
        redirect(https, 302, urlOf(http, "/image.png"));
        assertImageIsServedFrom(urlOf(https, "/redirect"));
    }

    @Test
    public void followsRelativeRedirect() throws Exception {
        redirect(http, 307, "/image.png");
        assertImageIsServedFrom(urlOf(http, "/redirect"));
    }

    @Test(timeout = 30000, expected = IOException.class)
    public void stopsOnRedirectLoop() throws Exception {
        redirect(http, 302, "/redirect");
        ImageRendererExecutor.connecting(new URL(urlOf(http, "/redirect")));
    }

    @Test
    public void doesNotFollowRedirectToAnotherProtocol() throws Exception {
        final File file = folder.newFile("image.png");
        redirect(http, 302, file.toURI().toString());
        assertRejected(urlOf(http, "/redirect"), "302");
    }

    @Test
    public void rejectsErrors() throws Exception {
        assertRejected(urlOf(http, "/missing.png"), "404");
    }

    private static void redirect(HttpServer from, int code, String location) {
        from.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", location);
            exchange.sendResponseHeaders(code, -1);
            exchange.close();
        });
    }

    private static String urlOf(HttpServer server, String path) {
        return (server instanceof HttpsServer ? "https" : "http")
                + "://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private static void assertImageIsServedFrom(String url) throws IOException {
        try (InputStream stream = ImageRendererExecutor.connecting(new URL(url)).getInputStream()) {
            final BufferedImage image = ImageIO.read(stream);
            assertNotNull(image);
            assertEquals(3, image.getWidth());
            assertEquals(2, image.getHeight());
        }
    }

    private static void assertRejected(String url, String code) {
        try {
            ImageRendererExecutor.connecting(new URL(url));
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(code));
            return;
        }
        fail("Expected the connection to be rejected");
    }

    /**
     * Uses the JDK's keytool, as there is no public API to generate a certificate.
     */
    private SSLContext createSelfSignedContext() throws Exception {
        final File keyStoreFile = new File(folder.getRoot(), "keystore");
        final Process keytool = new ProcessBuilder(
                System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool",
                "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=127.0.0.1", "-ext", "san=ip:127.0.0.1", "-storetype", "PKCS12",
                "-storepass", new String(PASSWORD), "-keystore", keyStoreFile.getPath())
                .redirectErrorStream(true)
                .redirectOutput(new File(folder.getRoot(), "keytool.log"))
                .start();
        assertEquals("keytool failed", 0, keytool.waitFor());

        final KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream stream = new FileInputStream(keyStoreFile)) {
            keyStore.load(stream, PASSWORD);
        }
        final KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(keyStore, PASSWORD);
        final TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keyStore);

        final SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
        return context;
    }
}
