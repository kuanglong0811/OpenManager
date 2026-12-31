/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ImpersonationLevel
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.NamedPipe
import com.hierynomus.smbj.share.PipeShare
import com.rapid7.client.dcerpc.Interface
import com.rapid7.client.dcerpc.mssrvs.messages.NetrShareEnumRequest
import com.rapid7.client.dcerpc.mssrvs.objects.ShareInfo1
import com.rapid7.client.dcerpc.transport.RPCTransport
import java.io.Closeable
import java.io.IOException
import java.util.EnumSet

/**
 * The connection that asks a server for its shares. `SMBTransportFactories.SRVSVC` opens the pipe
 * with MAXIMUM_ALLOWED only: macOS takes that as no access at all, so signing in worked and then
 * the list failed with STATUS_ACCESS_DENIED (#44). Here reading and writing are asked for by name.
 */
class ShareListTransport private constructor(private val pipe: NamedPipe) : RPCTransport(), Closeable {
    @Throws(IOException::class)
    override fun transact(packetOut: ByteArray, packetIn: ByteArray): Int =
        copyTo(packetIn, pipe.transact(packetOut))

    @Throws(IOException::class)
    override fun write(packetOut: ByteArray) {
        pipe.write(packetOut, 0, packetOut.size)
    }

    @Throws(IOException::class)
    override fun read(packetIn: ByteArray): Int = pipe.read(packetIn, 0, packetIn.size)

    /**
     * The shares of the server. [ServerService][com.rapid7.client.dcerpc.mssrvs.ServerService] asks
     * for 1 MB of them at most, and macOS refuses any limit with ERROR_INVALID_PARAMETER.
     */
    @Throws(IOException::class)
    fun listShares(): List<ShareInfo1> {
        val response = call(NetrShareEnumRequest.NetShareEnumRequest1(MAX_PREFERRED_LENGTH, null))
        if (response.returnValue != 0) {
            throw IOException("NetrShareEnum returned error code ${response.returnValue}")
        }
        return response.shareEnumStruct.shareInfoContainer?.buffer?.toList() ?: emptyList()
    }

    private fun copyTo(packetIn: ByteArray, bytes: ByteArray): Int {
        if (bytes.size > packetIn.size) throw IOException("RPC answer of ${bytes.size} bytes")
        bytes.copyInto(packetIn)
        return bytes.size
    }

    override fun close() {
        pipe.close()
    }

    companion object {
        private const val MAX_PREFERRED_LENGTH = 0xFFFFFFFFL

        @Throws(IOException::class, SMBRuntimeException::class)
        fun open(session: Session): ShareListTransport {
            val share = session.connectShare("IPC$") as? PipeShare
                ?: throw IOException("IPC$ is not a pipe share")
            val pipe = share.open(
                "srvsvc", SMB2ImpersonationLevel.Impersonation,
                EnumSet.of(
                    AccessMask.FILE_READ_DATA, AccessMask.FILE_WRITE_DATA,
                    AccessMask.FILE_APPEND_DATA, AccessMask.FILE_READ_EA, AccessMask.FILE_WRITE_EA,
                    AccessMask.FILE_READ_ATTRIBUTES, AccessMask.FILE_WRITE_ATTRIBUTES,
                    AccessMask.READ_CONTROL, AccessMask.SYNCHRONIZE
                ),
                null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null
            )
            val transport = ShareListTransport(pipe)
            var successful = false
            try {
                transport.bind(Interface.SRVSVC_V3_0, Interface.NDR_32BIT_V2)
                successful = true
            } finally {
                if (!successful) runCatching { transport.close() }
            }
            return transport
        }
    }
}
