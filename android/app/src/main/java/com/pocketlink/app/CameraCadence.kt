package com.pocketlink.app

/** Pace against a timeline, so camera callback jitter does not halve the requested FPS. */
internal class CameraCadence {
    private var next=0L
    fun allow(now:Long,fps:Int):Boolean {
        require(fps in 1..60)
        val period=1_000_000_000L/fps
        if(next!=0L&&now<next-2_000_000L)return false
        next=if(next==0L||now-next>period)now+period else next+period
        return true
    }
}
