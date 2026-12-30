package com.mazda.mrccdiag;

import java.util.Locale;

/**
 * Parsed UDS response payload with NRC decoding and hex/ASCII helpers.
 */
public class UdsResponse {
    public final boolean ok;
    public final boolean isNegative;
    public final int sid;       // positive response SID (e.g. 0x62, 0x71, 0x54, 0x50) or 0x7F
    public final int reqSid;    // on 0x7F, the rejected request SID
    public final int nrc;       // on 0x7F, the NRC byte (e.g. 0x22)
    public final byte[] payload;
    public final String error;
    public final String raw;

    private UdsResponse(boolean ok, boolean isNegative, int sid, int reqSid, int nrc,
                        byte[] payload, String error, String raw) {
        this.ok = ok;
        this.isNegative = isNegative;
        this.sid = sid;
        this.reqSid = reqSid;
        this.nrc = nrc;
        this.payload = payload;
        this.error = error;
        this.raw = raw;
    }

    public static UdsResponse error(String err, String raw) {
        return new UdsResponse(false, false, 0, 0, 0, new byte[0], err, raw);
    }

    public static UdsResponse fromPayload(byte[] payload, String raw) {
        if (payload == null || payload.length == 0) {
            return error("EMPTY_PAYLOAD", raw);
        }
        int sid = payload[0] & 0xFF;
        if (sid == 0x7F && payload.length >= 3) {
            int rsid = payload[1] & 0xFF;
            int nrc = payload[2] & 0xFF;
            return new UdsResponse(false, true, 0x7F, rsid, nrc, payload,
                    String.format(Locale.US, "NRC 0x%02X (%s) on SID 0x%02X", nrc, nrcName(nrc), rsid), raw);
        }
        return new UdsResponse(true, false, sid, 0, 0, payload, null, raw);
    }

    public String payloadHex() {
        return toHex(payload);
    }

    public static String toHex(byte[] data) {
        if (data == null || data.length == 0) return "";
        StringBuilder sb = new StringBuilder(data.length * 3);
        for (int i = 0; i < data.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format(Locale.US, "%02X", data[i] & 0xFF));
        }
        return sb.toString();
    }

    public static String toPrintableAscii(byte[] data, int offset) {
        if (data == null || offset >= data.length) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = offset; i < data.length; i++) {
            int b = data[i] & 0xFF;
            if (b >= 32 && b < 127) sb.append((char) b);
            else if (b == 0) continue;
            else sb.append('.');
        }
        return sb.toString().trim();
    }

    public static String formatDtc(int b0, int b1, int ftb) {
        char[] prefix = {'P', 'C', 'B', 'U'};
        char p = prefix[(b0 >> 6) & 0x03];
        int d1 = (b0 >> 4) & 0x03;
        int d2 = b0 & 0x0F;
        int d3 = (b1 >> 4) & 0x0F;
        int d4 = b1 & 0x0F;
        return String.format(Locale.US, "%c%d%X%X%X-%02X", p, d1, d2, d3, d4, ftb & 0xFF);
    }

    public static String decodeStatusByte(int st) {
        StringBuilder sb = new StringBuilder();
        if ((st & 0x01) != 0) sb.append("TestFailed ");
        if ((st & 0x02) != 0) sb.append("ThisOpCycle ");
        if ((st & 0x04) != 0) sb.append("Pending ");
        if ((st & 0x08) != 0) sb.append("Confirmed ");
        if ((st & 0x20) != 0) sb.append("FailedSinceClear ");
        if ((st & 0x80) != 0) sb.append("WarningLamp ");
        return sb.toString().trim();
    }

    public static String nrcName(int nrc) {
        switch (nrc & 0xFF) {
            case 0x10: return "generalReject";
            case 0x11: return "serviceNotSupported";
            case 0x12: return "subFunctionNotSupported";
            case 0x13: return "incorrectMessageLengthOrInvalidFormat";
            case 0x14: return "responseTooLong";
            case 0x21: return "busyRepeatRequest";
            case 0x22: return "conditionsNotCorrect";
            case 0x24: return "requestSequenceError";
            case 0x25: return "noResponseFromSubnetComponent";
            case 0x26: return "failurePreventsExecutionOfRequestedAction";
            case 0x31: return "requestOutOfRange";
            case 0x33: return "securityAccessDenied";
            case 0x35: return "invalidKey";
            case 0x36: return "exceededNumberOfAttempts";
            case 0x37: return "requiredTimeDelayNotExpired";
            case 0x70: return "uploadDownloadNotAccepted";
            case 0x71: return "transferDataSuspended";
            case 0x72: return "generalProgrammingFailure";
            case 0x73: return "wrongBlockSequenceCounter";
            case 0x78: return "requestCorrectlyReceived-ResponsePending";
            case 0x7E: return "subFunctionNotSupportedInActiveSession";
            case 0x7F: return "serviceNotSupportedInActiveSession";
            case 0x81: return "rpmTooHigh";
            case 0x82: return "rpmTooLow";
            case 0x83: return "engineIsRunning";
            case 0x84: return "engineIsNotRunning";
            case 0x88: return "vehicleSpeedTooHigh";
            case 0x89: return "vehicleSpeedTooLow";
            case 0x8F: return "brakeSwitchNotClosed";
            case 0x90: return "shifterLeverNotInPark";
            case 0x92: return "voltageTooHigh";
            case 0x93: return "voltageTooLow";
            default: return "unknownNRC";
        }
    }
}
