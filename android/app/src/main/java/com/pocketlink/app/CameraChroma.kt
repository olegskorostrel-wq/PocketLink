package com.pocketlink.app

import java.nio.ByteBuffer

/** Bulk-read camera planes, including padding, pixel strides and nonzero buffer origins. */
internal object CameraChroma {
    fun copy(w:Int,h:Int,u:ByteBuffer,uStride:Int,uPixel:Int,v:ByteBuffer,vStride:Int,vPixel:Int,result:ByteArray){
        require(w>0&&h>0&&w%2==0&&h%2==0)
        val ub=u.duplicate();val vb=v.duplicate();val uOrigin=ub.position();val vOrigin=vb.position()
        val columns=w/2;val uRow=ByteArray((columns-1)*uPixel+1);val vRow=ByteArray((columns-1)*vPixel+1)
        for(row in 0 until h/2){
            ub.position(uOrigin+row*uStride);ub.get(uRow)
            vb.position(vOrigin+row*vStride);vb.get(vRow)
            val offset=w*h+row*w
            for(col in 0 until columns){result[offset+col*2]=vRow[col*vPixel];result[offset+col*2+1]=uRow[col*uPixel]}
        }
    }
}
