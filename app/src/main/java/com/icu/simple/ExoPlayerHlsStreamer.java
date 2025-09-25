package com.icu.simple;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

public class ExoPlayerHlsStreamer {
    private static final String TAG = "ExoPlayerHlsStreamer";
    
    private Context context;
    private String outputDir;
    private String playlistPath;
    private AtomicBoolean isStreaming = new AtomicBoolean(false);
    private AtomicInteger segmentCounter = new AtomicInteger(0);
    private byte[] currentFrame = null;
    private final Object frameLock = new Object();
    
    // 日志控制
    private long lastLogTime = 0;
    private static final long LOG_INTERVAL_MS = 2000; // 2秒输出一次日志
    
    // 内存存储HLS片段
    private Map<String, byte[]> segmentMemory = new ConcurrentHashMap<>();
    
    // 内存存储播放列表
    private String playlistContent = "";
    private final Object playlistLock = new Object();
    
    // HLS参数
    private int segmentDuration = 2; // 2秒片段
    private int maxSegments = 15; // 保持15个片段 (30秒视频)
    
    public ExoPlayerHlsStreamer(Context context) {
        this.context = context;
        this.outputDir = context.getFilesDir().getAbsolutePath() + "/hls";
        this.playlistPath = outputDir + "/playlist.m3u8";
        
        // 创建输出目录
        File dir = new File(outputDir);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        
        Log.i(TAG, "ExoPlayerHlsStreamer initialized successfully");
        Log.i(TAG, "Output directory: " + outputDir);
        Log.i(TAG, "Playlist path: " + playlistPath);
        Log.i(TAG, "Segment duration: " + segmentDuration + " seconds");
        Log.i(TAG, "Max segments: " + maxSegments);
    }
    
    public boolean startStreaming() {
        if (isStreaming.get()) {
            Log.w(TAG, "HLS streaming is already running");
            return false;
        }
        
        try {
            // 清理旧文件
            clearOldSegments();
            
            // 启动片段生成线程
            new Thread(this::generateSegments).start();
            
            isStreaming.set(true);
            Log.i(TAG, "HLS streaming started successfully");
            Log.i(TAG, "Segment generation thread started");
            Log.i(TAG, "HLS playlist will be available at: " + playlistPath);
            return true;
            
        } catch (Exception e) {
            Log.e(TAG, "Error starting HLS streaming", e);
            return false;
        }
    }
    
    public void stopStreaming() {
        if (!isStreaming.get()) {
            return;
        }
        
        isStreaming.set(false);
        Log.i(TAG, "HLS streaming stopped successfully");
        Log.i(TAG, "Segment generation thread terminated");
    }
    
    public boolean isStreaming() {
        return isStreaming.get();
    }
    
    public void updateFrame(byte[] frameData) {
        if (frameData == null || frameData.length == 0) {
            Log.w(TAG, "Received null or empty frame data");
            return;
        }

        synchronized (frameLock) {
            currentFrame = frameData;
            // 控制日志输出频率
            long currentTime = System.currentTimeMillis();
            if (currentTime - lastLogTime >= LOG_INTERVAL_MS) {
                Log.d(TAG, "Frame received for HLS processing, size: " + frameData.length + " bytes");
                lastLogTime = currentTime;
            }
        }
    }
    
    // 新增：直接处理H.264数据
    public void addH264Frame(byte[] h264Data, long presentationTimeUs, boolean isKeyFrame) {
        if (h264Data == null || h264Data.length == 0) {
            Log.w(TAG, "Received null or empty H264 data");
            return;
        }

        synchronized (frameLock) {
            // 将H.264数据直接存储为当前帧
            currentFrame = h264Data;
            
            // 控制日志输出频率
            long currentTime = System.currentTimeMillis();
            if (currentTime - lastLogTime >= LOG_INTERVAL_MS) {
                Log.d(TAG, "H264 frame received - size: " + h264Data.length + " bytes, " +
                      "keyframe: " + isKeyFrame + ", pts: " + presentationTimeUs);
                lastLogTime = currentTime;
            }
        }
    }
    
    // 测试方法：生成一个测试帧
    public void generateTestFrame() {
        Log.i(TAG, "Generating test frame for HLS");
        // 创建一个简单的测试JPEG数据（最小JPEG文件头）
        byte[] testJpeg = new byte[] {
            (byte)0xFF, (byte)0xD8, (byte)0xFF, (byte)0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
            0x01, 0x01, 0x00, 0x48, 0x00, 0x48, 0x00, 0x00, (byte)0xFF, (byte)0xDB, 0x00, 0x43, 0x00,
            (byte)0xFF, (byte)0xD9
        };
        updateFrame(testJpeg);
        Log.i(TAG, "Test frame generated and sent to HLS processor");
    }
    
    public String getPlaylistPath() {
        return playlistPath;
    }
    
    public String getOutputDir() {
        return outputDir;
    }
    
    private void generateSegments() {
        Log.i(TAG, "HLS segment generation thread started");
        int totalSegments = 0;
        long startTime = System.currentTimeMillis();
        
        while (isStreaming.get()) {
            try {
                synchronized (frameLock) {
                    if (currentFrame != null) {
                        // 创建新的片段
                        String segmentName = String.format("segment_%03d.ts", segmentCounter.get());
                        String segmentPath = outputDir + "/" + segmentName;
                        
                        Log.d(TAG, "Generating HLS segment: " + segmentName);
                        
                        // 将数据写入片段文件（支持H.264和JPEG）
                        long segmentStartTime = System.currentTimeMillis();
                        writeFrameToSegment(currentFrame, segmentPath);
                        long segmentWriteTime = System.currentTimeMillis() - segmentStartTime;
                        
                        // 更新播放列表
                        updatePlaylist();
                        
                        // 清理旧片段
                        cleanupOldSegments();
                        
                        segmentCounter.incrementAndGet();
                        totalSegments++;
                        
                        Log.d(TAG, "HLS segment generated successfully: " + segmentName + 
                              ", Write time: " + segmentWriteTime + "ms, Total segments: " + totalSegments);
                    } else {
                        Log.v(TAG, "No frame data available for HLS segment generation");
                    }
                }
                
                // 等待片段时长
                Thread.sleep(segmentDuration * 1000);
                
            } catch (Exception e) {
                Log.e(TAG, "Error generating HLS segment", e);
            }
        }
        
        long totalTime = System.currentTimeMillis() - startTime;
        Log.i(TAG, "HLS segment generation thread ended - Total segments: " + totalSegments + 
              ", Duration: " + totalTime + "ms");
    }
    
    private void writeFrameToSegment(byte[] frameData, String segmentPath) {
        // 检测数据类型：H.264数据通常以0x00 0x00 0x00 0x01开头
        if (frameData.length >= 4 && 
            frameData[0] == 0x00 && frameData[1] == 0x00 && 
            frameData[2] == 0x00 && frameData[3] == 0x01) {
            // 这是H.264数据
            writeH264ToSegment(frameData, segmentPath);
        } else {
            // 假设是JPEG数据
            writeJpegToSegment(frameData, segmentPath);
        }
    }
    
    private void writeH264ToSegment(byte[] h264Data, String segmentPath) {
        try {
            // 创建H.264 TS片段
            ByteArrayOutputStream segmentStream = new ByteArrayOutputStream();
            
            // 创建多个TS包来包含H.264数据
            int tsPacketSize = 188;
            int payloadSize = tsPacketSize - 6; // 减去TS包头大小（6字节）
            int offset = 0;
            int continuityCounter = 0;
            
            while (offset < h264Data.length) {
                byte[] tsPacket = new byte[tsPacketSize];
                
                // TS包头
                tsPacket[0] = 0x47; // Sync byte
                tsPacket[1] = 0x40; // Transport error indicator = 0, Payload unit start indicator = 1
                tsPacket[2] = 0x00; // PID high
                tsPacket[3] = 0x10; // PID low (0x10 = 16)
                tsPacket[4] = (byte) (0x10 | (continuityCounter & 0x0F)); // Adaptation field control = 01, Continuity counter
                tsPacket[5] = 0x00; // Adaptation field length
                
                // 计算实际载荷大小
                int actualPayloadSize = Math.min(payloadSize, h264Data.length - offset);
                System.arraycopy(h264Data, offset, tsPacket, 6, actualPayloadSize);
                
                // 填充剩余字节
                for (int i = 6 + actualPayloadSize; i < tsPacketSize; i++) {
                    tsPacket[i] = (byte) 0xFF;
                }
                
                segmentStream.write(tsPacket);
                offset += actualPayloadSize;
                continuityCounter = (continuityCounter + 1) % 16;
            }
            
            // 将片段数据存储到内存
            byte[] segmentData = segmentStream.toByteArray();
            String segmentName = segmentPath.substring(segmentPath.lastIndexOf('/') + 1);
            segmentMemory.put(segmentName, segmentData);
            
            Log.i(TAG, "H264 segment stored in memory: " + segmentName + " (size: " + segmentData.length + " bytes)");
            
            segmentStream.close();
            
        } catch (Exception e) {
            Log.e(TAG, "Error writing H264 to segment", e);
        }
    }
    
    private void writeJpegToSegment(byte[] jpegData, String segmentPath) {
        try {
            // 创建更标准的TS片段，包含多个TS包
            ByteArrayOutputStream segmentStream = new ByteArrayOutputStream();
            
            // 创建多个TS包来包含JPEG数据
            int tsPacketSize = 188;
            int payloadSize = tsPacketSize - 6; // 减去TS包头大小（6字节）
            int offset = 0;
            int continuityCounter = 0;
            
            while (offset < jpegData.length) {
                byte[] tsPacket = new byte[tsPacketSize];
                
                // TS包头
                tsPacket[0] = 0x47; // Sync byte
                tsPacket[1] = 0x40; // Transport error indicator = 0, Payload unit start indicator = 1
                tsPacket[2] = 0x00; // PID high
                tsPacket[3] = 0x10; // PID low (0x10 = 16)
                tsPacket[4] = 0x00; // Transport scrambling control = 00, Adaptation field control = 01
                tsPacket[5] = (byte)(continuityCounter & 0x0F); // Continuity counter
                
                // 计算当前包的有效载荷大小
                int currentPayloadSize = Math.min(payloadSize, jpegData.length - offset);
                
                // 复制JPEG数据到TS包
                System.arraycopy(jpegData, offset, tsPacket, 6, currentPayloadSize);
                
                // 如果包没有填满，用0填充
                for (int i = 6 + currentPayloadSize; i < tsPacketSize; i++) {
                    tsPacket[i] = 0x00;
                }
                
                segmentStream.write(tsPacket);
                offset += currentPayloadSize;
                continuityCounter++;
            }
            
            byte[] segmentData = segmentStream.toByteArray();
            segmentStream.close();
            
            // 存储到内存中
            String segmentName = new File(segmentPath).getName();
            segmentMemory.put(segmentName, segmentData);
            
            Log.i(TAG, "HLS segment stored in memory: " + segmentName + " (size: " + segmentData.length + " bytes)");
            Log.i(TAG, "Total segments in memory: " + segmentMemory.size() + "/" + maxSegments);
        } catch (Exception e) {
            Log.e(TAG, "Error writing segment", e);
        }
    }
    
    private byte[] createTsHeader() {
        // 创建更标准的TS包头，让ExoPlayer能够正确识别
        byte[] header = new byte[188]; // TS包大小
        header[0] = 0x47; // Sync byte
        header[1] = 0x40; // Transport error indicator = 0, Payload unit start indicator = 1
        header[2] = 0x00; // PID high
        header[3] = 0x10; // PID low (0x10 = 16)
        header[4] = 0x00; // Transport scrambling control = 00, Adaptation field control = 01
        header[5] = 0x00; // Continuity counter = 0
        
        // 添加PES包头信息
        header[6] = 0x00; // PES start code prefix
        header[7] = 0x00;
        header[8] = 0x01;
        header[9] = (byte)0xE0; // Stream ID (video)
        header[10] = 0x00; // PES packet length (will be updated)
        header[11] = 0x00;
        header[12] = (byte)0x84; // PES flags
        header[13] = 0x00; // PES header data length
        header[14] = 0x00; // PTS
        header[15] = 0x00;
        header[16] = 0x00;
        header[17] = 0x00;
        header[18] = 0x00;
        
        // 填充剩余字节
        for (int i = 19; i < 188; i++) {
            header[i] = 0x00;
        }
        
        return header;
    }
    
    private void updatePlaylist() {
        try {
            StringBuilder playlist = new StringBuilder();
            playlist.append("#EXTM3U\n");
            playlist.append("#EXT-X-VERSION:3\n");
            playlist.append("#EXT-X-TARGETDURATION:").append(segmentDuration + 1).append("\n");
            playlist.append("#EXT-X-MEDIA-SEQUENCE:").append(Math.max(0, segmentCounter.get() - maxSegments + 1)).append("\n");
            
            // 对于直播流，不添加ENDLIST标记
            // playlist.append("#EXT-X-PLAYLIST-TYPE:EVENT\n");
            
            // 添加最近的片段
            int startSeq = Math.max(0, segmentCounter.get() - maxSegments + 1);
            for (int i = startSeq; i <= segmentCounter.get(); i++) {
                String segmentName = "segment_" + String.format("%03d", i) + ".ts";
                if (segmentMemory.containsKey(segmentName)) {
                    playlist.append("#EXTINF:").append(segmentDuration).append(".0,\n");
                    playlist.append(segmentName).append("\n");
                }
            }
            
            // 存储到内存中
            synchronized (playlistLock) {
                playlistContent = playlist.toString();
            }
            
            // 同时写入文件（用于调试和兼容性）
            try {
                FileOutputStream fos = new FileOutputStream(playlistPath);
                fos.write(playlistContent.getBytes("UTF-8"));
                fos.close();
            } catch (IOException e) {
                Log.w(TAG, "Failed to write playlist to file, but content is available in memory", e);
            }
            
            Log.v(TAG, "HLS playlist updated in memory: " + playlistContent.length() + " bytes");
            Log.v(TAG, "Playlist content:\n" + playlistContent);
            
        } catch (Exception e) {
            Log.e(TAG, "Error updating playlist", e);
        }
    }
    
    private void cleanupOldSegments() {
        try {
            int currentSeq = segmentCounter.get();
            int oldSeq = currentSeq - maxSegments;
            
            if (oldSeq >= 0) {
                String oldSegmentName = String.format("segment_%03d.ts", oldSeq);
                
                // 从内存中删除旧片段
                if (segmentMemory.remove(oldSegmentName) != null) {
                    Log.i(TAG, "Removed old HLS segment from memory: " + oldSegmentName);
                    Log.i(TAG, "Remaining segments in memory: " + segmentMemory.size() + "/" + maxSegments);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error cleaning up old segments", e);
        }
    }
    
    private void clearOldSegments() {
        try {
            // 清空内存中的片段
            segmentMemory.clear();
            Log.i(TAG, "Cleared all HLS segments from memory");
        } catch (Exception e) {
            Log.e(TAG, "Error clearing old segments", e);
        }
    }
    
    // 获取内存中的片段数据
    public byte[] getSegmentData(String segmentName) {
        return segmentMemory.get(segmentName);
    }
    
    // 检查片段是否存在
    public boolean hasSegment(String segmentName) {
        return segmentMemory.containsKey(segmentName);
    }
    
    // 获取内存中的片段列表（用于调试）
    public String[] getAvailableSegments() {
        return segmentMemory.keySet().toArray(new String[0]);
    }
    
    // 获取内存片段统计信息
    public String getMemoryStats() {
        return "Segments in memory: " + segmentMemory.size() + "/" + maxSegments + 
               ", Total duration: " + (segmentMemory.size() * segmentDuration) + "s";
    }
    
    // 获取内存中的播放列表内容
    public String getPlaylistContent() {
        synchronized (playlistLock) {
            return playlistContent;
        }
    }
    
    // 检查播放列表是否可用
    public boolean hasPlaylist() {
        synchronized (playlistLock) {
            return !playlistContent.isEmpty();
        }
    }
}
