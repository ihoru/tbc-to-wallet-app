package su.iho.tbc2wallet.probe

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test
import su.iho.tbc2wallet.webhook.Webhook

class RedirectProbe {
    @Test fun probe() {
        val final = MockWebServer().apply { start() }
        val first = MockWebServer().apply { start() }
        final.enqueue(MockResponse().setResponseCode(401))
        // Same port, other host name: localhost -> 127.0.0.1
        first.enqueue(MockResponse().setResponseCode(307).setHeader("Location", final.url("/hook").toString().replace("localhost", "127.0.0.1")))
        val r = OkHttpClient().newCall(Webhook.request(first.url("/hook").toString(), "Bearer s3cret", "{}")).execute()
        println("PROBE final code=${r.code}")
        val got = final.takeRequest()
        println("PROBE first host=${first.url("/")} final saw method=${got.method} auth=${got.getHeader("Authorization")} host=${got.getHeader("Host")}")
    }
}
