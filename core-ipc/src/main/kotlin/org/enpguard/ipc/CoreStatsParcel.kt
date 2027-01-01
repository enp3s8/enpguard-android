// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.ipc

import android.os.Parcel
import android.os.Parcelable

data class CoreStatsParcel(
    val txBytes: Long = 0L,
    val rxBytes: Long = 0L,
    val activeConnections: Int = 0,
) : Parcelable {
    constructor(parcel: Parcel) : this(
        txBytes = parcel.readLong(),
        rxBytes = parcel.readLong(),
        activeConnections = parcel.readInt(),
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeLong(txBytes)
        parcel.writeLong(rxBytes)
        parcel.writeInt(activeConnections)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<CoreStatsParcel> {
        override fun createFromParcel(parcel: Parcel): CoreStatsParcel = CoreStatsParcel(parcel)
        override fun newArray(size: Int): Array<CoreStatsParcel?> = arrayOfNulls(size)
    }
}
