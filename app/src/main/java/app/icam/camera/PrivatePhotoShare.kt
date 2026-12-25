package app.icam.camera

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** Preserve compressed image data, drop all source APP/COM metadata, and restore only orientation. */
internal object PrivatePhotoShare {
    fun copy(context:Context, photo:Uri):Uri {
        val folder=File(context.cacheDir,"private-shares").apply { mkdirs() }
        folder.listFiles()?.filter { System.currentTimeMillis()-it.lastModified()>24*60*60*1000L }?.forEach { it.delete() }
        val resolver=context.contentResolver
        val orientation=checkNotNull(resolver.openInputStream(photo)).use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_UNDEFINED)
        }
        val file=File.createTempFile("icam-photo-",".jpg",folder)
        try {
            checkNotNull(resolver.openInputStream(photo)).buffered().use { input ->
                file.outputStream().buffered().use { output -> strip(input,output) }
            }
            if(orientation in 2..8) ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION,orientation.toString()); saveAttributes()
            }
            return FileProvider.getUriForFile(context,"${context.packageName}.media",file)
        } catch(e:Exception) { file.delete(); throw e }
    }

    fun strip(input:InputStream,output:OutputStream) {
        fun read():Int = input.read().also { check(it>=0) { "Truncated JPEG" } }
        check(read()==255 && read()==216) { "Not JPEG" }
        output.write(255); output.write(216)
        var entropy=false
        var sawScan=false
        val buffer=ByteArray(8192)
        while(true) {
            val first=read()
            if(first!=255 && entropy) { output.write(first); continue }
            check(first==255) { "Invalid JPEG marker" }
            var marker=read()
            while(marker==255) marker=read()
            if(entropy && (marker==0 || marker in 208..215)) { output.write(255); output.write(marker); continue }
            entropy=false
            if(marker==217) { check(sawScan); output.write(255); output.write(217); return }
            check(marker in 192..254 && marker!=216 && marker !in 208..215) { "Invalid JPEG marker" }
            val n0=read(); val n1=read(); var left=(n0*256+n1)-2
            check(left>=0) { "Invalid JPEG segment" }
            val keep=marker !in 224..239 && marker!=254
            if(keep) { output.write(255); output.write(marker); output.write(n0); output.write(n1) }
            while(left>0) {
                val n=input.read(buffer,0,minOf(left,buffer.size)); check(n>0) { "Truncated JPEG segment" }
                if(keep) output.write(buffer,0,n)
                left-=n
            }
            if(marker==218) { entropy=true; sawScan=true }
        }
    }
}
