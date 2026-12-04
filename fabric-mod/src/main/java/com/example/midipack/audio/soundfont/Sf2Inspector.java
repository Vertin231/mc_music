package com.example.midipack.audio.soundfont;

import com.example.midipack.instruments.mapping.PitchRange;
import org.lwjgl.BufferUtils;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryStack;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;

/**
 * Pure-Java RIFF sfbk parser for SF2 and SF3 soundfonts.
 * <ul>
 *     <li>{@link #inspect(Path)} reads INFO + pdta chunks via SeekableByteChannel without loading smpl PCM.</li>
 *     <li>{@link #decodeSf3ToSf2Bytes(byte[])} decompresses SF3 Ogg Vorbis samples via LWJGL STBVorbis into standard SF2 2.01 bytes.</li>
 * </ul>
 */
public final class Sf2Inspector {
    private static final int OP_KEY_RANGE = 43;
    private static final int OP_VEL_RANGE = 44;
    private static final int OP_INSTRUMENT = 41;
    private static final int OP_SAMPLE_ID = 53;
    private static final int SF3_SAMPLE_COMPRESSED_BIT = 0x10;

    private Sf2Inspector() {}

    private record Phdr(String name, int preset, int bank, int bagIndex) {}
    private record Bag(int genIndex, int modIndex) {}
    private record Gen(int oper, int lo, int hi, int amountU16) {}
    private record Inst(String name, int bagIndex) {}

    public static SoundbankMetadata inspect(Path path) throws IOException {
        try (SeekableByteChannel ch = Files.newByteChannel(path, StandardOpenOption.READ)) {
            long fileSize = ch.size();
            if (fileSize < 12) throw new IOException("File too small to be SF2/SF3: " + path.getFileName());

            ByteBuffer hdr = readFully(ch, 12);
            hdr.order(ByteOrder.LITTLE_ENDIAN);
            String riffId = fourCc(hdr, 0);
            long riffSize = Integer.toUnsignedLong(hdr.getInt(4));
            String formType = fourCc(hdr, 8);
            if (!"RIFF".equals(riffId) || !"sfbk".equals(formType)) {
                throw new IOException("Invalid SoundFont header (expected RIFF/sfbk): " + path.getFileName());
            }

            long endPos = Math.min(fileSize, 8L + riffSize);
            String name = path.getFileName().toString();
            String author = "";
            String copyright = "";
            String comments = "";
            int major = 2;
            int minor = 1;
            boolean hasCompressedSamples = false;

            byte[] phdrBytes = null, pbagBytes = null, pgenBytes = null;
            byte[] instBytes = null, ibagBytes = null, igenBytes = null, shdrBytes = null;

            while (ch.position() + 8 <= endPos) {
                ByteBuffer chunkHdr = readFully(ch, 8);
                chunkHdr.order(ByteOrder.LITTLE_ENDIAN);
                String chunkId = fourCc(chunkHdr, 0);
                long chunkSize = Integer.toUnsignedLong(chunkHdr.getInt(4));
                long chunkStart = ch.position();
                long nextChunk = chunkStart + chunkSize + (chunkSize & 1L);

                if ("LIST".equals(chunkId) && chunkSize >= 4) {
                    ByteBuffer listTypeBuf = readFully(ch, 4);
                    String listType = fourCc(listTypeBuf, 0);
                    long listEnd = Math.min(endPos, chunkStart + chunkSize);

                    while (ch.position() + 8 <= listEnd) {
                        ByteBuffer subHdr = readFully(ch, 8);
                        subHdr.order(ByteOrder.LITTLE_ENDIAN);
                        String subId = fourCc(subHdr, 0);
                        long subSize = Integer.toUnsignedLong(subHdr.getInt(4));
                        long subStart = ch.position();
                        long nextSub = subStart + subSize + (subSize & 1L);

                        if ("INFO".equals(listType)) {
                            if (subSize <= 65_536) {
                                byte[] data = readBytes(ch, (int) subSize);
                                switch (subId) {
                                    case "ifil" -> {
                                        if (data.length >= 4) {
                                            ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
                                            major = Short.toUnsignedInt(bb.getShort(0));
                                            minor = Short.toUnsignedInt(bb.getShort(2));
                                        }
                                    }
                                    case "INAM" -> name = zString(data);
                                    case "IENG" -> author = zString(data);
                                    case "ICOP" -> copyright = zString(data);
                                    case "ICMT" -> comments = zString(data);
                                    default -> {}
                                }
                            }
                        } else if ("pdta".equals(listType)) {
                            if (subSize <= 32 * 1024 * 1024) {
                                switch (subId) {
                                    case "phdr" -> phdrBytes = readBytes(ch, (int) subSize);
                                    case "pbag" -> pbagBytes = readBytes(ch, (int) subSize);
                                    case "pgen" -> pgenBytes = readBytes(ch, (int) subSize);
                                    case "inst" -> instBytes = readBytes(ch, (int) subSize);
                                    case "ibag" -> ibagBytes = readBytes(ch, (int) subSize);
                                    case "igen" -> igenBytes = readBytes(ch, (int) subSize);
                                    case "shdr" -> shdrBytes = readBytes(ch, (int) subSize);
                                    default -> {}
                                }
                            }
                        }
                        ch.position(Math.min(endPos, nextSub));
                    }
                }
                ch.position(Math.min(endPos, nextChunk));
            }

            if (phdrBytes == null || shdrBytes == null) {
                throw new IOException("Incomplete SF2/SF3 pdta chunk in " + path.getFileName());
            }

            int sampleCount = Math.max(0, (shdrBytes.length / 46) - 1);
            for (int i = 0; i < sampleCount; i++) {
                int sampleType = Short.toUnsignedInt(ByteBuffer.wrap(shdrBytes, i * 46 + 44, 2)
                        .order(ByteOrder.LITTLE_ENDIAN).getShort());
                if ((sampleType & SF3_SAMPLE_COMPRESSED_BIT) != 0) {
                    hasCompressedSamples = true;
                    break;
                }
            }

            SoundbankFormat format = (major == 3 || hasCompressedSamples ||
                    path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".sf3"))
                    ? SoundbankFormat.SF3 : SoundbankFormat.SF2;

            List<PresetMetadata> presets = extractPresets(phdrBytes, pbagBytes, pgenBytes, instBytes, ibagBytes, igenBytes);
            return new SoundbankMetadata(format, name, author, copyright, comments, major, minor, sampleCount, presets);
        }
    }

    /**
     * Decodes an SF3 byte array (Ogg Vorbis compressed samples) into a standard SF2 2.01 byte array.
     * If the input is already uncompressed SF2, returns it unchanged.
     */
    public static byte[] decodeSf3ToSf2Bytes(byte[] sf3Bytes) throws IOException {
        if (sf3Bytes.length < 12) throw new IOException("Invalid SoundFont byte stream.");
        ByteBuffer root = ByteBuffer.wrap(sf3Bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (!"RIFF".equals(fourCc(root, 0)) || !"sfbk".equals(fourCc(root, 8))) {
            throw new IOException("Expected RIFF/sfbk SoundFont stream.");
        }

        // Parse top-level LISTs
        Map<String, List<Chunk>> listSubchunks = new LinkedHashMap<>();
        int pos = 12;
        int end = Math.min(sf3Bytes.length, 8 + root.getInt(4));
        while (pos + 8 <= end) {
            String cid = fourCc(root, pos);
            int csize = root.getInt(pos + 4);
            int cdataStart = pos + 8;
            int nextPos = cdataStart + csize + (csize & 1);
            if ("LIST".equals(cid) && csize >= 4 && cdataStart + 4 <= sf3Bytes.length) {
                String listType = fourCc(root, cdataStart);
                List<Chunk> subs = new ArrayList<>();
                int sp = cdataStart + 4;
                int send = Math.min(sf3Bytes.length, cdataStart + csize);
                while (sp + 8 <= send) {
                    String sid = fourCc(root, sp);
                    int ssize = root.getInt(sp + 4);
                    int sdata = sp + 8;
                    int sEnd = Math.min(sf3Bytes.length, sdata + ssize);
                    subs.add(new Chunk(sid, Arrays.copyOfRange(sf3Bytes, sdata, sEnd)));
                    sp = sdata + ssize + (ssize & 1);
                }
                listSubchunks.put(listType, subs);
            }
            pos = nextPos;
        }

        List<Chunk> infoChunks = listSubchunks.get("INFO");
        List<Chunk> sdtaChunks = listSubchunks.get("sdta");
        List<Chunk> pdtaChunks = listSubchunks.get("pdta");
        if (sdtaChunks == null || pdtaChunks == null) {
            throw new IOException("Missing sdta or pdta LIST chunk.");
        }

        byte[] smplData = findChunk(sdtaChunks, "smpl");
        byte[] shdrData = findChunk(pdtaChunks, "shdr");
        if (smplData == null || shdrData == null) {
            throw new IOException("Missing smpl or shdr chunk.");
        }

        int numRecords = shdrData.length / 46;
        boolean anyCompressed = false;
        for (int i = 0; i < numRecords - 1; i++) {
            int sampleType = Short.toUnsignedInt(ByteBuffer.wrap(shdrData, i * 46 + 44, 2)
                    .order(ByteOrder.LITTLE_ENDIAN).getShort());
            if ((sampleType & SF3_SAMPLE_COMPRESSED_BIT) != 0) {
                anyCompressed = true;
                break;
            }
        }
        if (!anyCompressed) {
            return sf3Bytes;
        }

        ByteArrayOutputStream pcmOut = new ByteArrayOutputStream(smplData.length * 4);
        byte[] newShdr = Arrays.copyOf(shdrData, shdrData.length);
        ByteBuffer newShdrBuf = ByteBuffer.wrap(newShdr).order(ByteOrder.LITTLE_ENDIAN);
        int currentSampleOffset = 0;

        for (int i = 0; i < numRecords - 1; i++) {
            int base = i * 46;
            int dwStart = newShdrBuf.getInt(base + 20);
            int dwEnd = newShdrBuf.getInt(base + 24);
            int dwStartloop = newShdrBuf.getInt(base + 28);
            int dwEndloop = newShdrBuf.getInt(base + 32);
            int sampleType = Short.toUnsignedInt(newShdrBuf.getShort(base + 44));

            short[] decodedSamples;
            if ((sampleType & SF3_SAMPLE_COMPRESSED_BIT) != 0) {
                int byteStart = Math.max(0, Math.min(smplData.length, dwStart));
                int byteEnd = Math.max(byteStart, Math.min(smplData.length, dwEnd));
                decodedSamples = decodeVorbisMono16(smplData, byteStart, byteEnd - byteStart);
            } else {
                // Uncompressed sample: dwStart/dwEnd are in sample frames (2 bytes each)
                int sStart = Math.max(0, Math.min(smplData.length / 2, dwStart));
                int sEnd = Math.max(sStart, Math.min(smplData.length / 2, dwEnd));
                decodedSamples = new short[sEnd - sStart];
                ByteBuffer bb = ByteBuffer.wrap(smplData, sStart * 2, decodedSamples.length * 2)
                        .order(ByteOrder.LITTLE_ENDIAN);
                for (int s = 0; s < decodedSamples.length; s++) decodedSamples[s] = bb.getShort();
                // Convert global loop points to local relative offsets
                dwStartloop = Math.max(0, dwStartloop - sStart);
                dwEndloop = Math.max(dwStartloop, dwEndloop - sStart);
            }

            int sampleLen = decodedSamples.length;
            byte[] pcmBytes = new byte[(sampleLen + 46) * 2]; // +46 SF2 zero-padding frames
            ByteBuffer pcmBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN);
            for (short s : decodedSamples) pcmBuf.putShort(s);
            pcmOut.write(pcmBytes);

            int newStart = currentSampleOffset;
            int newEnd = newStart + sampleLen;
            int clampedLoopStart = Math.max(0, Math.min(sampleLen, dwStartloop));
            int clampedLoopEnd = Math.max(clampedLoopStart, Math.min(sampleLen, dwEndloop));

            newShdrBuf.putInt(base + 20, newStart);
            newShdrBuf.putInt(base + 24, newEnd);
            newShdrBuf.putInt(base + 28, newStart + clampedLoopStart);
            newShdrBuf.putInt(base + 32, newStart + clampedLoopEnd);
            newShdrBuf.putShort(base + 44, (short) (sampleType & ~SF3_SAMPLE_COMPRESSED_BIT));

            currentSampleOffset = newEnd + 46;
        }

        // Update ifil to 2.01
        if (infoChunks != null) {
            for (int i = 0; i < infoChunks.size(); i++) {
                if ("ifil".equals(infoChunks.get(i).id)) {
                    byte[] ver = new byte[4];
                    ByteBuffer.wrap(ver).order(ByteOrder.LITTLE_ENDIAN).putShort((short) 2).putShort((short) 1);
                    infoChunks.set(i, new Chunk("ifil", ver));
                }
            }
        }
        replaceChunk(sdtaChunks, "smpl", pcmOut.toByteArray());
        replaceChunk(pdtaChunks, "shdr", newShdr);

        return rebuildRiffSfbk(infoChunks, sdtaChunks, pdtaChunks);
    }

    private static short[] decodeVorbisMono16(byte[] data, int offset, int length) throws IOException {
        if (length <= 0) return new short[0];
        ByteBuffer input = BufferUtils.createByteBuffer(length);
        input.put(data, offset, length);
        input.flip();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer error = stack.mallocInt(1);
            long vorbis = STBVorbis.stb_vorbis_open_memory(input, error, null);
            if (vorbis == 0L) {
                throw new IOException("STBVorbis failed to open SF3 sample (error " + error.get(0) + ")");
            }
            try {
                STBVorbisInfo info = STBVorbisInfo.malloc(stack);
                STBVorbis.stb_vorbis_get_info(vorbis, info);
                int channels = Math.max(1, info.channels());
                int totalFrames = Math.max(0, STBVorbis.stb_vorbis_stream_length_in_samples(vorbis));
                if (totalFrames == 0) return new short[0];

                ShortBuffer interleaved = BufferUtils.createShortBuffer(totalFrames * channels);
                int decodedFrames = STBVorbis.stb_vorbis_get_samples_short_interleaved(vorbis, channels, interleaved);
                if (decodedFrames <= 0) return new short[0];

                short[] mono = new short[decodedFrames];
                if (channels == 1) {
                    interleaved.get(mono, 0, decodedFrames);
                } else {
                    for (int f = 0; f < decodedFrames; f++) {
                        int sum = 0;
                        for (int c = 0; c < channels; c++) {
                            sum += interleaved.get(f * channels + c);
                        }
                        mono[f] = (short) (sum / channels);
                    }
                }
                return mono;
            } finally {
                STBVorbis.stb_vorbis_close(vorbis);
            }
        }
    }

    private static List<PresetMetadata> extractPresets(byte[] phdrBytes, byte[] pbagBytes, byte[] pgenBytes,
                                                       byte[] instBytes, byte[] ibagBytes, byte[] igenBytes) {
        List<Phdr> phdrs = parsePhdrs(phdrBytes);
        List<Bag> pbags = parseBags(pbagBytes);
        List<Gen> pgens = parseGens(pgenBytes);
        List<Inst> insts = parseInsts(instBytes);
        List<Bag> ibags = parseBags(ibagBytes);
        List<Gen> igens = parseGens(igenBytes);

        List<PresetMetadata> result = new ArrayList<>();
        for (int pi = 0; pi + 1 < phdrs.size(); pi++) {
            Phdr p = phdrs.get(pi);
            int bagStart = p.bagIndex();
            int bagEnd = Math.min(pbags.size() - 1, phdrs.get(pi + 1).bagIndex());

            int minKey = 127;
            int maxKey = 0;
            boolean foundKeyZone = false;
            boolean hasVelLayers = false;
            int zoneCount = 0;

            for (int bi = bagStart; bi < bagEnd; bi++) {
                int genStart = pbags.get(bi).genIndex();
                int genEnd = Math.min(pgens.size(), pbags.get(bi + 1).genIndex());
                int pLoKey = 0, pHiKey = 127;
                int instIdx = -1;
                for (int gi = genStart; gi < genEnd; gi++) {
                    Gen g = pgens.get(gi);
                    if (g.oper() == OP_KEY_RANGE) {
                        pLoKey = g.lo();
                        pHiKey = g.hi();
                    } else if (g.oper() == OP_VEL_RANGE && (g.lo() > 0 || g.hi() < 127)) {
                        hasVelLayers = true;
                    } else if (g.oper() == OP_INSTRUMENT) {
                        instIdx = g.amountU16();
                    }
                }
                if (instIdx >= 0 && instIdx + 1 < insts.size()) {
                    Inst inst = insts.get(instIdx);
                    int ibStart = inst.bagIndex();
                    int ibEnd = Math.min(ibags.size() - 1, insts.get(instIdx + 1).bagIndex());
                    for (int ibi = ibStart; ibi < ibEnd; ibi++) {
                        int igStart = ibags.get(ibi).genIndex();
                        int igEnd = Math.min(igens.size(), ibags.get(ibi + 1).genIndex());
                        int iLoKey = 0, iHiKey = 127;
                        boolean hasSample = false;
                        for (int igi = igStart; igi < igEnd; igi++) {
                            Gen ig = igens.get(igi);
                            if (ig.oper() == OP_KEY_RANGE) {
                                iLoKey = ig.lo();
                                iHiKey = ig.hi();
                            } else if (ig.oper() == OP_VEL_RANGE && (ig.lo() > 0 || ig.hi() < 127)) {
                                hasVelLayers = true;
                            } else if (ig.oper() == OP_SAMPLE_ID) {
                                hasSample = true;
                            }
                        }
                        if (hasSample) {
                            int lo = Math.max(pLoKey, iLoKey);
                            int hi = Math.min(pHiKey, iHiKey);
                            if (lo <= hi) {
                                minKey = Math.min(minKey, lo);
                                maxKey = Math.max(maxKey, hi);
                                foundKeyZone = true;
                                zoneCount++;
                            }
                        }
                    }
                }
            }

            PitchRange sampleRange = (foundKeyZone && minKey <= maxKey)
                    ? new PitchRange(minKey, maxKey)
                    : PitchRange.FULL_MIDI;
            result.add(new PresetMetadata(p.bank(), p.preset(), p.name(), sampleRange, PitchRange.FULL_MIDI,
                    hasVelLayers, zoneCount));
        }
        Collections.sort(result);
        return result;
    }

    private static List<Phdr> parsePhdrs(byte[] data) {
        List<Phdr> list = new ArrayList<>();
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        for (int off = 0; off + 38 <= data.length; off += 38) {
            String name = zString(data, off, 20);
            int preset = Short.toUnsignedInt(bb.getShort(off + 20));
            int bank = Short.toUnsignedInt(bb.getShort(off + 22));
            int bag = Short.toUnsignedInt(bb.getShort(off + 24));
            list.add(new Phdr(name, preset, bank, bag));
        }
        return list;
    }

    private static List<Inst> parseInsts(byte[] data) {
        if (data == null) return List.of();
        List<Inst> list = new ArrayList<>();
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        for (int off = 0; off + 22 <= data.length; off += 22) {
            list.add(new Inst(zString(data, off, 20), Short.toUnsignedInt(bb.getShort(off + 20))));
        }
        return list;
    }

    private static List<Bag> parseBags(byte[] data) {
        if (data == null) return List.of();
        List<Bag> list = new ArrayList<>();
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        for (int off = 0; off + 4 <= data.length; off += 4) {
            list.add(new Bag(Short.toUnsignedInt(bb.getShort(off)), Short.toUnsignedInt(bb.getShort(off + 2))));
        }
        return list;
    }

    private static List<Gen> parseGens(byte[] data) {
        if (data == null) return List.of();
        List<Gen> list = new ArrayList<>();
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        for (int off = 0; off + 4 <= data.length; off += 4) {
            int oper = Short.toUnsignedInt(bb.getShort(off));
            int lo = Byte.toUnsignedInt(data[off + 2]);
            int hi = Byte.toUnsignedInt(data[off + 3]);
            int u16 = Short.toUnsignedInt(bb.getShort(off + 2));
            list.add(new Gen(oper, lo, hi, u16));
        }
        return list;
    }

    private record Chunk(String id, byte[] data) {}

    private static byte[] findChunk(List<Chunk> list, String id) {
        for (Chunk c : list) if (c.id.equals(id)) return c.data;
        return null;
    }

    private static void replaceChunk(List<Chunk> list, String id, byte[] newData) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(id)) {
                list.set(i, new Chunk(id, newData));
                return;
            }
        }
        list.add(new Chunk(id, newData));
    }

    private static byte[] rebuildRiffSfbk(List<Chunk> info, List<Chunk> sdta, List<Chunk> pdta) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write("sfbk".getBytes(StandardCharsets.US_ASCII));
        if (info != null) writeList(body, "INFO", info);
        writeList(body, "sdta", sdta);
        writeList(body, "pdta", pdta);
        byte[] bodyBytes = body.toByteArray();

        ByteArrayOutputStream out = new ByteArrayOutputStream(8 + bodyBytes.length);
        out.write("RIFF".getBytes(StandardCharsets.US_ASCII));
        writeIntLe(out, bodyBytes.length);
        out.write(bodyBytes);
        return out.toByteArray();
    }

    private static void writeList(ByteArrayOutputStream out, String listType, List<Chunk> chunks) throws IOException {
        ByteArrayOutputStream inner = new ByteArrayOutputStream();
        inner.write(listType.getBytes(StandardCharsets.US_ASCII));
        for (Chunk c : chunks) {
            inner.write(c.id.getBytes(StandardCharsets.US_ASCII));
            writeIntLe(inner, c.data.length);
            inner.write(c.data);
            if ((c.data.length & 1) != 0) inner.write(0);
        }
        byte[] innerBytes = inner.toByteArray();
        out.write("LIST".getBytes(StandardCharsets.US_ASCII));
        writeIntLe(out, innerBytes.length);
        out.write(innerBytes);
    }

    private static void writeIntLe(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }

    private static ByteBuffer readFully(SeekableByteChannel ch, int count) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(count);
        while (buf.hasRemaining()) {
            if (ch.read(buf) < 0) throw new IOException("Unexpected EOF in SoundFont");
        }
        buf.flip();
        return buf;
    }

    private static byte[] readBytes(SeekableByteChannel ch, int count) throws IOException {
        return readFully(ch, count).array();
    }

    private static String fourCc(ByteBuffer buf, int offset) {
        byte[] b = new byte[4];
        for (int i = 0; i < 4; i++) b[i] = buf.get(offset + i);
        return new String(b, StandardCharsets.US_ASCII);
    }

    private static String zString(byte[] data) {
        return zString(data, 0, data.length);
    }

    private static String zString(byte[] data, int off, int len) {
        int end = off;
        int max = Math.min(data.length, off + len);
        while (end < max && data[end] != 0) end++;
        return new String(data, off, end - off, StandardCharsets.UTF_8).trim();
    }
}
