package com.onepeloton.workoutservices.library.core.dto.metrics

import android.os.Parcel
import android.os.Parcelable
import androidx.annotation.Keep

// Older Android releases unpack the whole metrics Bundle on first access, including
// this optional source marker. Preserve the vendor's wire names and single-int layout.
@Keep
internal sealed class MetricsUpdateSource : Parcelable {
    final override fun describeContents() = 0
    final override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeInt(1)

    @Keep class App : MetricsUpdateSource() {
        companion object { @JvmField val CREATOR = marker(::App) }
    }
    @Keep class Hardware : MetricsUpdateSource() {
        companion object { @JvmField val CREATOR = marker(::Hardware) }
    }
    @Keep class Unknown : MetricsUpdateSource() {
        companion object { @JvmField val CREATOR = marker(::Unknown) }
    }
}

private inline fun <reified T : Parcelable> marker(crossinline create: () -> T) =
    object : Parcelable.Creator<T> {
        override fun createFromParcel(source: Parcel): T {
            source.readInt()
            return create()
        }
        override fun newArray(size: Int) = arrayOfNulls<T>(size)
    }
