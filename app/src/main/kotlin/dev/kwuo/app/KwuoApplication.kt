package dev.kwuo.app

import android.app.Application
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

class KwuoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Android ships a stripped system "BC" provider lacking X25519/EC algorithms
        // that SSHJ requests by name. Replace it once at startup with the full provider.
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
    }
}
