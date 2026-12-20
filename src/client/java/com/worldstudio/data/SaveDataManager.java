package com.worldstudio.data;

import com.worldstudio.WorldStudioClient;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class SaveDataManager {
    private SaveDataManager() {}

    public static long computeFolderSize(Path dir) {
        if (!Files.isDirectory(dir)) return 0L;
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile)
                    .mapToLong(p -> {
                        try { return Files.size(p); } catch (IOException e) { return 0L; }
                    })
                    .sum();
        } catch (IOException e) {
            return 0L;
        }
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format("%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format("%.1f MB", mb);
        return String.format("%.2f GB", mb / 1024.0);
    }

    public static CompoundTag readNbtFile(Path file) {
        if (file == null || !Files.isRegularFile(file)) return null;
        try {
            return NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        } catch (IOException e) {
            WorldStudioClient.LOGGER.warn("Failed to read NBT {}", file, e);
            return null;
        }
    }

    public static boolean writeNbtAtomic(Path file, CompoundTag root) {
        if (file == null || root == null) return false;
        Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
        Path old = file.resolveSibling(file.getFileName().toString() + "_old");
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            NbtIo.writeCompressed(root, tmp);
            if (Files.exists(file)) {
                Files.move(file, old, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            WorldStudioClient.LOGGER.warn("Failed to write NBT {}", file, e);
            return false;
        }
    }

    public static CompoundTag readLevelDat(Path worldDir) {
        return readNbtFile(worldDir.resolve("level.dat"));
    }

    public static boolean writeLevelDat(Path worldDir, CompoundTag root) {
        return writeNbtAtomic(worldDir.resolve("level.dat"), root);
    }

    public static long readSeed(Path worldDir, CompoundTag levelRoot) {
        CompoundTag wgsFile = readNbtFile(worldDir.resolve("data").resolve("minecraft").resolve("world_gen_settings.dat"));
        if (wgsFile != null && wgsFile.contains("data")) {
            CompoundTag d = wgsFile.getCompoundOrEmpty("data");
            if (d.contains("seed")) return d.getLongOr("seed", 0L);
        }
        if (levelRoot != null && levelRoot.contains("Data")) {
            CompoundTag data = levelRoot.getCompoundOrEmpty("Data");
            if (data.contains("WorldGenSettings")) {
                long s = data.getCompoundOrEmpty("WorldGenSettings").getLongOr("seed", 0L);
                if (s != 0L) return s;
            }
            return data.getLongOr("RandomSeed", 0L);
        }
        return 0L;
    }

    public static long readDayTime(Path worldDir, CompoundTag levelRoot) {
        CompoundTag clocks = readNbtFile(worldDir.resolve("data").resolve("minecraft").resolve("world_clocks.dat"));
        if (clocks != null && clocks.contains("data")) {
            CompoundTag d = clocks.getCompoundOrEmpty("data");
            if (d.contains("minecraft:overworld")) {
                return d.getCompoundOrEmpty("minecraft:overworld").getLongOr("total_ticks", 6000L);
            }
        }
        if (levelRoot != null && levelRoot.contains("Data")) {
            return levelRoot.getCompoundOrEmpty("Data").getLongOr("DayTime", 6000L);
        }
        return 6000L;
    }

    public static void writeDayTime(Path worldDir, CompoundTag levelRoot, long ticks) {
        Path clocksPath = worldDir.resolve("data").resolve("minecraft").resolve("world_clocks.dat");
        CompoundTag clocks = readNbtFile(clocksPath);
        if (clocks != null && clocks.contains("data")) {
            CompoundTag d = clocks.getCompoundOrEmpty("data");
            CompoundTag ow = d.getCompoundOrEmpty("minecraft:overworld");
            ow.putLong("total_ticks", ticks);
            d.put("minecraft:overworld", ow);
            clocks.put("data", d);
            writeNbtAtomic(clocksPath, clocks);
        }
        if (levelRoot != null && levelRoot.contains("Data")) {
            CompoundTag data = levelRoot.getCompoundOrEmpty("Data");
            data.putLong("DayTime", ticks);
            data.putLong("Time", ticks);
            levelRoot.put("Data", data);
        }
    }

    public static int readWeather(Path worldDir, CompoundTag levelRoot) {
        CompoundTag weather = readNbtFile(worldDir.resolve("data").resolve("minecraft").resolve("weather.dat"));
        if (weather != null && weather.contains("data")) {
            CompoundTag d = weather.getCompoundOrEmpty("data");
            boolean r = d.getByteOr("raining", (byte) 0) != 0;
            boolean t = d.getByteOr("thundering", (byte) 0) != 0;
            return t ? 2 : (r ? 1 : 0);
        }
        if (levelRoot != null && levelRoot.contains("Data")) {
            CompoundTag data = levelRoot.getCompoundOrEmpty("Data");
            boolean r = data.getByteOr("raining", (byte) 0) != 0;
            boolean t = data.getByteOr("thundering", (byte) 0) != 0;
            return t ? 2 : (r ? 1 : 0);
        }
        return 0;
    }

    public static void writeWeather(Path worldDir, CompoundTag levelRoot, int mode) {
        Path wPath = worldDir.resolve("data").resolve("minecraft").resolve("weather.dat");
        CompoundTag weather = readNbtFile(wPath);
        if (weather != null && weather.contains("data")) {
            CompoundTag d = weather.getCompoundOrEmpty("data");
            d.putByte("raining", (byte) (mode > 0 ? 1 : 0));
            d.putByte("thundering", (byte) (mode == 2 ? 1 : 0));
            d.putInt("rain_time", mode > 0 ? 12000 : 0);
            d.putInt("thunder_time", mode == 2 ? 12000 : 0);
            d.putInt("clear_weather_time", mode == 0 ? 12000 : 0);
            weather.put("data", d);
            writeNbtAtomic(wPath, weather);
        }
        if (levelRoot != null && levelRoot.contains("Data")) {
            CompoundTag data = levelRoot.getCompoundOrEmpty("Data");
            data.putByte("raining", (byte) (mode > 0 ? 1 : 0));
            data.putByte("thundering", (byte) (mode == 2 ? 1 : 0));
            levelRoot.put("Data", data);
        }
    }

    public static CompoundTag readGameRules(Path worldDir, CompoundTag levelRoot) {
        CompoundTag gr = readNbtFile(worldDir.resolve("data").resolve("minecraft").resolve("game_rules.dat"));
        if (gr != null && gr.contains("data")) {
            return gr.getCompoundOrEmpty("data").copy();
        }
        if (levelRoot != null && levelRoot.contains("Data")) {
            return levelRoot.getCompoundOrEmpty("Data").getCompoundOrEmpty("GameRules").copy();
        }
        return new CompoundTag();
    }

    public static void writeGameRules(Path worldDir, CompoundTag levelRoot, CompoundTag rules) {
        Path grPath = worldDir.resolve("data").resolve("minecraft").resolve("game_rules.dat");
        CompoundTag gr = readNbtFile(grPath);
        if (gr != null) {
            gr.put("data", rules.copy());
            writeNbtAtomic(grPath, gr);
        } else if (levelRoot != null && levelRoot.contains("Data")) {
            CompoundTag data = levelRoot.getCompoundOrEmpty("Data");
            data.put("GameRules", rules.copy());
            levelRoot.put("Data", data);
        }
    }

    public static List<Path> scanPlayerDataFiles(Path worldDir) {
        List<Path> out = new ArrayList<>();
        for (Path dir : new Path[]{worldDir.resolve("players").resolve("data"), worldDir.resolve("playerdata")}) {
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> s = Files.list(dir)) {
                s.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".dat"))
                        .forEach(out::add);
            } catch (IOException ignored) {}
        }
        return out;
    }

    public static Map<Long, Integer> scanRegionChunks(Path regionDir) {
        Map<Long, Integer> chunks = new HashMap<>();
        if (regionDir == null || !Files.isDirectory(regionDir)) return chunks;
        try (Stream<Path> list = Files.list(regionDir)) {
            list.filter(p -> p.getFileName().toString().endsWith(".mca")).forEach(mca -> {
                String name = mca.getFileName().toString();
                String[] parts = name.split("\\.");
                if (parts.length != 4) return;
                int rx, rz;
                try {
                    rx = Integer.parseInt(parts[1]);
                    rz = Integer.parseInt(parts[2]);
                } catch (NumberFormatException e) {
                    return;
                }
                try (RandomAccessFile raf = new RandomAccessFile(mca.toFile(), "r")) {
                    if (raf.length() < 8192) return;
                    byte[] header = new byte[4096];
                    raf.readFully(header);
                    for (int i = 0; i < 1024; i++) {
                        int off = i * 4;
                        int sectorOffset = ((header[off] & 0xFF) << 16)
                                | ((header[off + 1] & 0xFF) << 8)
                                | (header[off + 2] & 0xFF);
                        int sectorCount = header[off + 3] & 0xFF;
                        if (sectorOffset > 0 && sectorCount > 0) {
                            int cx = (rx << 5) + (i & 31);
                            int cz = (rz << 5) + ((i >> 5) & 31);
                            long key = (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
                            chunks.put(key, sectorCount);
                        }
                    }
                } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
        return chunks;
    }

    /**
     * Decodes a single 16x16 chunk from an .mca file into 256 packed RGB colors (0xRRGGBB) and 256 surface Y heights.
     */
    public static int[][] decodeMcaChunkSurface(Path regionDir, int chunkX, int chunkZ) {
        if (regionDir == null || !Files.isDirectory(regionDir)) return null;
        int rx = Math.floorDiv(chunkX, 32);
        int rz = Math.floorDiv(chunkZ, 32);
        Path mca = regionDir.resolve("r." + rx + "." + rz + ".mca");
        if (!Files.isRegularFile(mca)) return null;
        int lx = Math.floorMod(chunkX, 32);
        int lz = Math.floorMod(chunkZ, 32);
        int index = lx + lz * 32;
        try (RandomAccessFile raf = new RandomAccessFile(mca.toFile(), "r")) {
            if (raf.length() < 8192) return null;
            raf.seek(index * 4L);
            int loc = raf.readInt();
            int sectorOffset = (loc >>> 8) & 0xFFFFFF;
            int sectorCount = loc & 0xFF;
            if (sectorOffset < 2 || sectorCount == 0) return null;
            long byteOffset = sectorOffset * 4096L;
            if (byteOffset + 5 > raf.length()) return null;
            raf.seek(byteOffset);
            int len = raf.readInt();
            int comp = raf.readByte() & 0xFF;
            if (len <= 1 || len > sectorCount * 4096) return null;
            byte[] compressed = new byte[len - 1];
            raf.readFully(compressed);
            CompoundTag chunkTag;
            try (DataInputStream dis = new DataInputStream(
                    comp == 1 ? new GZIPInputStream(new ByteArrayInputStream(compressed))
                            : (comp == 2 ? new InflaterInputStream(new ByteArrayInputStream(compressed))
                            : new ByteArrayInputStream(compressed)))) {
                chunkTag = NbtIo.read(dis, NbtAccounter.unlimitedHeap());
            }
            ListTag sections = chunkTag.getListOrEmpty("sections");
            if (sections.isEmpty() && chunkTag.contains("Level")) {
                sections = chunkTag.getCompoundOrEmpty("Level").getListOrEmpty("Sections");
            }
            int[] colors = new int[256];
            int[] heights = new int[256];
            for (int i = 0; i < 256; i++) heights[i] = Integer.MIN_VALUE;

            // Sort sections descending by Y so first non-air block hit from top is surface
            List<CompoundTag> secList = new ArrayList<>();
            for (Tag t : sections) {
                if (t instanceof CompoundTag st) secList.add(st);
            }
            secList.sort((a, b) -> Integer.compare(b.getByteOr("Y", (byte) 0), a.getByteOr("Y", (byte) 0)));

            int filled = 0;
            for (CompoundTag sec : secList) {
                if (filled >= 256) break;
                int sy = sec.getByteOr("Y", (byte) 0);
                CompoundTag bs = sec.getCompoundOrEmpty("block_states");
                ListTag palette = bs.getListOrEmpty("palette");
                if (palette.isEmpty()) continue;
                int pSize = palette.size();
                int[] palColors = new int[pSize];
                boolean[] palAir = new boolean[pSize];
                boolean allAir = true;
                for (int pi = 0; pi < pSize; pi++) {
                    CompoundTag pe = palette.getCompoundOrEmpty(pi);
                    String bName = pe.getStringOr("Name", "minecraft:air");
                    if (bName.equals("minecraft:air") || bName.equals("minecraft:cave_air") || bName.equals("minecraft:void_air")) {
                        palAir[pi] = true;
                    } else {
                        allAir = false;
                        Identifier bid = Identifier.tryParse(bName);
                        Block blk = bid != null ? BuiltInRegistries.BLOCK.getValue(bid) : Blocks.STONE;
                        int mc = blk.defaultMapColor().col;
                        palColors[pi] = mc != 0 ? mc : 0x707070;
                    }
                }
                if (allAir) continue;
                long[] dataArr = bs.getLongArray("data").orElse(new long[0]);
                int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(Math.max(1, pSize - 1)));
                int perLong = 64 / bits;
                long mask = (1L << bits) - 1L;
                for (int ly = 15; ly >= 0 && filled < 256; ly--) {
                    for (int lz2 = 0; lz2 < 16; lz2++) {
                        for (int lx2 = 0; lx2 < 16; lx2++) {
                            int colIdx = (lz2 << 4) | lx2;
                            if (heights[colIdx] != Integer.MIN_VALUE) continue;
                            int pIdx = 0;
                            if (dataArr.length > 0 && pSize > 1) {
                                int blockIdx = (ly << 8) | (lz2 << 4) | lx2;
                                int longIdx = blockIdx / perLong;
                                int bitOff = (blockIdx % perLong) * bits;
                                if (longIdx < dataArr.length) {
                                    pIdx = (int) ((dataArr[longIdx] >>> bitOff) & mask);
                                }
                            }
                            if (pIdx >= 0 && pIdx < pSize && !palAir[pIdx]) {
                                colors[colIdx] = palColors[pIdx];
                                heights[colIdx] = (sy << 4) + ly;
                                filled++;
                            }
                        }
                    }
                }
            }
            return new int[][]{colors, heights};
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean deleteRegionChunk(Path regionDir, int chunkX, int chunkZ) {
        boolean ok = zeroMcaEntry(regionDir, chunkX, chunkZ);
        if (ok && regionDir.getParent() != null) {
            zeroMcaEntry(regionDir.getParent().resolve("entities"), chunkX, chunkZ);
            zeroMcaEntry(regionDir.getParent().resolve("poi"), chunkX, chunkZ);
        }
        return ok;
    }

    private static boolean zeroMcaEntry(Path dir, int chunkX, int chunkZ) {
        if (dir == null || !Files.isDirectory(dir)) return false;
        int rx = Math.floorDiv(chunkX, 32);
        int rz = Math.floorDiv(chunkZ, 32);
        Path mca = dir.resolve("r." + rx + "." + rz + ".mca");
        if (!Files.isRegularFile(mca)) return false;
        int lx = Math.floorMod(chunkX, 32);
        int lz = Math.floorMod(chunkZ, 32);
        int index = lx + lz * 32;
        try (RandomAccessFile raf = new RandomAccessFile(mca.toFile(), "rw")) {
            if (raf.length() < 8192) return false;
            raf.seek(index * 4L);
            raf.writeInt(0);
            raf.seek(4096L + index * 4L);
            raf.writeInt(0);
            return true;
        } catch (IOException e) {
            WorldStudioClient.LOGGER.warn("Failed to delete chunk ({}, {}) in {}", chunkX, chunkZ, mca, e);
            return false;
        }
    }

    public static Path backupWorldToZip(Path worldDir, Path backupsDir) throws IOException {
        Files.createDirectories(backupsDir);
        String safeName = worldDir.getFileName().toString().replaceAll("[^a-zA-Z0-9._-]", "_");
        Path zipPath = backupsDir.resolve(safeName + "_" + System.currentTimeMillis() + ".zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath));
             Stream<Path> walk = Files.walk(worldDir)) {
            for (Path file : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                String rel = worldDir.relativize(file).toString().replace('\\', '/');
                if (rel.equals("session.lock")) continue;
                zos.putNextEntry(new ZipEntry(safeName + "/" + rel));
                Files.copy(file, zos);
                zos.closeEntry();
            }
        }
        return zipPath;
    }

    public static void duplicateWorld(Path srcDir, Path destDir) throws IOException {
        try (Stream<Path> walk = Files.walk(srcDir)) {
            for (Path src : (Iterable<Path>) walk::iterator) {
                Path rel = srcDir.relativize(src);
                Path dst = destDir.resolve(rel);
                if (Files.isDirectory(src)) {
                    Files.createDirectories(dst);
                } else if (!src.getFileName().toString().equals("session.lock")) {
                    Files.copy(src, dst);
                }
            }
        }
        CompoundTag root = readLevelDat(destDir);
        if (root != null && root.contains("Data")) {
            CompoundTag data = root.getCompoundOrEmpty("Data");
            data.putString("LevelName", destDir.getFileName().toString());
            root.put("Data", data);
            writeLevelDat(destDir, root);
        }
    }

    public static void deleteDirectory(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) walk.sorted((a, b) -> b.compareTo(a))::iterator) {
                Files.deleteIfExists(p);
            }
        }
    }
}
