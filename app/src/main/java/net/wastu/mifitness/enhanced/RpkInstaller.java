package net.wastu.mifitness.enhanced;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.util.zip.CRC32;

/**
 * Installs net.wastu.mifitness.nav.rpk directly through Mi Fitness's own MiWearCoreClient
 * (20/1 prepare + 22/0 upload type 64 + mass channel). No OpenMemeBand required.
 */
final class RpkInstaller {

    interface Listener {
        void onProgress(String step, int cur, int max);
        void onDone(boolean ok, String msg);
    }

    private static final String TAG = "MiFitnessEnhanced/Install";
    private static final int TYPE_QUICK_APP = 20;
    private static final int SUB_PREPARE = 1;
    private static final int SUB_UNINSTALL = 3;
    private static final int F_RPK_CMD = 22;
    private static final int TYPE_UPLOAD = 22;
    private static final int SUB_UPLOAD = 0;
    private static final int F_UPLOAD_CMD = 24;
    private static final int UPLOAD_TYPE_APP = 64;
    private static final int DEFAULT_CHUNK = 4096;
    private static final int CORE_CALL_TYPE = 101;

    private RpkInstaller() {
    }

    static byte[] preparePacket(String pkg, int versionCode, int size) {
        return new ProtoWriter()
                .uint(1, TYPE_QUICK_APP)
                .uint(2, SUB_PREPARE)
                .message(F_RPK_CMD, new ProtoWriter()
                        .message(2, new ProtoWriter()
                                .string(1, pkg)
                                .uint(2, versionCode)
                                .uint(3, size)))
                .toByteArray();
    }

    static byte[] uninstallPacket(String pkg, byte[] fp) {
        ProtoWriter ref = new ProtoWriter().string(1, pkg);
        if (fp != null && fp.length > 0) ref.bytes(2, fp);
        return new ProtoWriter()
                .uint(1, TYPE_QUICK_APP)
                .uint(2, SUB_UNINSTALL)
                .message(F_RPK_CMD, new ProtoWriter().message(5, ref))
                .toByteArray();
    }

    static void uninstallAsync(XmsLookup xms, String did, String pkg, byte[] fp, Object coreCallback, Runnable onSent) {
        if (xms == null || !xms.hasCoreClient() || did == null || did.isEmpty() || pkg == null || pkg.isEmpty()) {
            return;
        }
        new Thread(() -> {
            try {
                byte[] pkt = uninstallPacket(pkg, fp);
                int rc = (int) xms.coreCallMethod.invoke(
                        xms.coreClientInstance, CORE_CALL_TYPE, did, pkt, Boolean.FALSE, coreCallback, 8_000);
                XposedCtx.log(TAG, "20/3 uninstall sent for " + pkg + " rc=" + rc);
                if (rc >= 0 && onSent != null) onSent.run();
            } catch (Throwable t) {
                XposedCtx.logErr(TAG, "20/3 uninstall failed for " + pkg, t);
            }
        }, "mfe-rpk-uninstall").start();
    }

    static byte[] uploadRequestPacket(byte[] rpk) throws Exception {
        byte[] md5 = MessageDigest.getInstance("MD5").digest(rpk);
        return new ProtoWriter()
                .uint(1, TYPE_UPLOAD)
                .uint(2, SUB_UPLOAD)
                .message(F_UPLOAD_CMD, new ProtoWriter()
                        .message(1, new ProtoWriter()
                                .uint(1, UPLOAD_TYPE_APP)
                                .bytes(2, md5)
                                .uint(3, rpk.length)))
                .toByteArray();
    }

    static byte[][] buildMassParts(byte[] rpk, int chunkSize) throws Exception {
        int partSize = chunkSize > 8 ? chunkSize : DEFAULT_CHUNK;
        byte[] md5 = MessageDigest.getInstance("MD5").digest(rpk);
        ByteArrayOutputStream header = new ByteArrayOutputStream(22);
        header.write(0);
        header.write(UPLOAD_TYPE_APP);
        header.write(md5);
        writeLe32(header, rpk.length);
        byte[] h = header.toByteArray();

        CRC32 crc = new CRC32();
        crc.update(h);
        crc.update(rpk);
        ByteArrayOutputStream trailer = new ByteArrayOutputStream(4);
        writeLe32(trailer, crc.getValue());
        byte[] tr = trailer.toByteArray();

        int total = h.length + rpk.length + tr.length;
        int room = partSize - 4;
        int count = (total + room - 1) / room;
        byte[][] parts = new byte[count][];
        for (int i = 0; i < count; i++) {
            int from = i * room;
            int to = Math.min(total, from + room);
            byte[] part = new byte[4 + to - from];
            part[0] = (byte) (count & 0xff);
            part[1] = (byte) ((count >>> 8) & 0xff);
            part[2] = (byte) ((i + 1) & 0xff);
            part[3] = (byte) (((i + 1) >>> 8) & 0xff);
            for (int j = from; j < to; j++) {
                byte b;
                if (j < h.length) b = h[j];
                else if (j < h.length + rpk.length) b = rpk[j - h.length];
                else b = tr[j - h.length - rpk.length];
                part[4 + j - from] = b;
            }
            parts[i] = part;
        }
        return parts;
    }

    static void installAsync(XmsLookup xms, String did, String pkg, int versionCode,
                             byte[] rpk, Object coreCallback, Listener listener) {
        if (xms == null || !xms.hasCoreClient() || did == null || did.isEmpty()) {
            String msg = "Band 10 is not connected in Mi Fitness";
            XposedCtx.log(TAG, "Cannot install RPK: " + msg);
            if (listener != null) listener.onDone(false, msg);
            return;
        }
        if (rpk == null || rpk.length == 0) {
            String msg = "Bundled nav app package is missing";
            XposedCtx.log(TAG, "Cannot install RPK: " + msg);
            if (listener != null) listener.onDone(false, msg);
            return;
        }
        new Thread(() -> {
            int massId = -1;
            Method closeMass = null;
            try {
                byte[][] parts = buildMassParts(rpk, DEFAULT_CHUNK);
                int total = parts.length;
                if (listener != null) listener.onProgress("Preparing Band 10...", 0, total);

                Object client = xms.coreClientInstance;
                Method call = xms.coreCallMethod;
                Method openMass = client.getClass().getMethod("openMassChannel", String.class);
                Method sendMass = client.getClass().getMethod("sendMassData", int.class, byte[].class, xms.coreCallbackClass, int.class);
                closeMass = client.getClass().getMethod("closeMassChannel", int.class);

                byte[] prep = preparePacket(pkg, versionCode, rpk.length);
                int r1 = (int) call.invoke(client, CORE_CALL_TYPE, did, prep, Boolean.FALSE, coreCallback, 8_000);
                XposedCtx.log(TAG, "20/1 prepare sent rc=" + r1 + " (" + rpk.length + "b)");
                if (r1 < 0) {
                    if (listener != null) listener.onDone(false, "Band rejected prepare request (rc=" + r1 + ")");
                    return;
                }
                Thread.sleep(600L);

                if (listener != null) listener.onProgress("Opening transfer channel...", 0, total);
                byte[] upReq = uploadRequestPacket(rpk);
                int r2 = (int) call.invoke(client, CORE_CALL_TYPE, did, upReq, Boolean.FALSE, coreCallback, 8_000);
                XposedCtx.log(TAG, "22/0 upload request sent rc=" + r2);
                if (r2 < 0) {
                    if (listener != null) listener.onDone(false, "Band rejected upload request (rc=" + r2 + ")");
                    return;
                }
                Thread.sleep(600L);

                massId = (int) openMass.invoke(client, did);
                XposedCtx.log(TAG, "openMassChannel massId=" + massId);
                if (massId < 0) {
                    if (listener != null) listener.onDone(false, "Failed to open transfer channel (id=" + massId + ")");
                    return;
                }
                for (int i = 0; i < total; i++) {
                    if (listener != null) listener.onProgress("Uploading app (" + (i + 1) + "/" + total + ")...", i + 1, total);
                    sendMass.invoke(client, massId, parts[i], coreCallback, 15_000);
                    Thread.sleep(120L);
                }
                XposedCtx.log(TAG, "Sent " + total + " mass parts for " + pkg);
                if (listener != null) listener.onProgress("Verifying install on Band 10...", total, total);
                Thread.sleep(1_200L);
                if (listener != null) listener.onDone(true, "Upload complete");
            } catch (Throwable t) {
                XposedCtx.logErr(TAG, "RPK install failed", t);
                if (listener != null) {
                    String err = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                    listener.onDone(false, "Install failed: " + err);
                }
            } finally {
                if (massId >= 0 && closeMass != null) {
                    try {
                        closeMass.invoke(xms.coreClientInstance, massId);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "mfe-rpk-install").start();
    }

    private static void writeLe32(ByteArrayOutputStream out, long v) {
        out.write((int) (v & 0xff));
        out.write((int) ((v >>> 8) & 0xff));
        out.write((int) ((v >>> 16) & 0xff));
        out.write((int) ((v >>> 24) & 0xff));
    }
}
