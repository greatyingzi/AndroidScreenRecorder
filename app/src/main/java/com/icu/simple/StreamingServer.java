package com.icu.simple;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.io.File;

import com.koushikdutta.async.AsyncServer;
import com.koushikdutta.async.ByteBufferList;
import com.koushikdutta.async.http.server.AsyncHttpServer;
import com.koushikdutta.async.http.server.AsyncHttpServerRequest;
import com.koushikdutta.async.http.server.AsyncHttpServerResponse;
import com.koushikdutta.async.http.server.HttpServerRequestCallback;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

public class StreamingServer {
    private static final String TAG = "StreamingServer";
    private static final int DEFAULT_PORT = 9999;
    
    private AsyncHttpServer server;
    private AsyncServer asyncServer;
    private int port;
    private boolean isRunning = false;
    private Context context;
    
    // 用于存储视频帧数据
    private ConcurrentLinkedQueue<byte[]> videoFrameQueue = new ConcurrentLinkedQueue<>();
    private byte[] currentFrame = null;
    private final Object frameLock = new Object();
    
    // HLS流媒体
    private ExoPlayerHlsStreamer hlsStreamer;
    
    // LiveRecorder引用（用于测试）
    private LiveRecorder liveRecorder;
    
    // 日志控制
    private long lastLogTime = 0;
    private static final long LOG_INTERVAL_MS = 2000; // 2秒输出一次日志
    private int noFrameCount = 0;
    
    public StreamingServer(Context context) {
        this.context = context;
        this.port = DEFAULT_PORT;
        this.hlsStreamer = new ExoPlayerHlsStreamer(context);
    }
    
    public StreamingServer(Context context, int port) {
        this.context = context;
        this.port = port;
        this.hlsStreamer = new ExoPlayerHlsStreamer(context);
    }
    
    public boolean start() {
        if (isRunning) {
            Log.w(TAG, "Server is already running");
            return false;
        }
        
        try {
            server = new AsyncHttpServer();
            asyncServer = new AsyncServer();
            
            setupRoutes();
            
            server.listen(asyncServer, port);
            isRunning = true;
            
            // 启动HLS流
            hlsStreamer.startStreaming();
            
            Log.i(TAG, "Streaming server started successfully on port " + port);
            Log.i(TAG, "Server configuration:");
            Log.i(TAG, "  - Port: " + port);
            Log.i(TAG, "  - IP Address: " + getLocalIpAddress());
            Log.i(TAG, "  - HLS streaming: " + (hlsStreamer != null ? "Enabled" : "Disabled"));
            Log.i(TAG, "Access URLs:");
            Log.i(TAG, "  - Web interface: http://" + getLocalIpAddress() + ":" + port);
            Log.i(TAG, "  - MJPEG stream: http://" + getLocalIpAddress() + ":" + port + "/stream");
            Log.i(TAG, "  - HLS stream: http://" + getLocalIpAddress() + ":" + port + "/hls/playlist.m3u8");
            Log.i(TAG, "  - Test page: http://" + getLocalIpAddress() + ":" + port + "/test");
            Log.i(TAG, "  - ExoPlayer test: http://" + getLocalIpAddress() + ":" + port + "/exoplayer");
            
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to start server", e);
            return false;
        }
    }
    
    public void stop() {
        if (!isRunning) {
            return;
        }
        
        try {
            // 停止HLS流
            if (hlsStreamer != null) {
                hlsStreamer.stopStreaming();
            }
            
            if (server != null) {
                server.stop();
            }
            if (asyncServer != null) {
                asyncServer.stop();
            }
            isRunning = false;
            Log.i(TAG, "Streaming server stopped successfully");
            Log.i(TAG, "All HTTP routes and HLS streaming terminated");
        } catch (Exception e) {
            Log.e(TAG, "Error stopping server", e);
        }
    }
    
    public boolean isRunning() {
        return isRunning;
    }
    
    public int getPort() {
        return port;
    }
    
    public String getLocalIpAddress() {
        try {
            List<NetworkInterface> interfaces = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface intf : interfaces) {
                List<InetAddress> addrs = Collections.list(intf.getInetAddresses());
                for (InetAddress addr : addrs) {
                    if (!addr.isLoopbackAddress() && addr.getAddress().length == 4) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error getting IP address", e);
        }
        return "127.0.0.1";
    }
    
    private void setupRoutes() {
        Log.i(TAG, "Setting up HTTP routes...");
        
        // 主页面 - 显示直播界面
        server.get("/", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.i(TAG, "Main page requested: " + request.getPath());
                response.getHeaders().add("Content-Type", "text/html; charset=UTF-8");
                response.send(loadWebInterface());
            }
        });
        
        // MJPEG流 - 用于实时显示
        server.get("/stream", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.i(TAG, "MJPEG stream requested: " + request.getPath());
                response.getHeaders().add("Content-Type", "multipart/x-mixed-replace; boundary=frame");
                response.getHeaders().add("Cache-Control", "no-cache");
                response.getHeaders().add("Connection", "close");
                response.getHeaders().add("Access-Control-Allow-Origin", "*");
                
                // 开始流式传输
                startMjpegStream(response);
            }
        });
        
        // HLS播放列表
        server.get("/hls/playlist.m3u8", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.d(TAG, "HLS playlist requested by client");
                response.getHeaders().add("Content-Type", "application/vnd.apple.mpegurl");
                response.getHeaders().add("Cache-Control", "no-cache");
                response.getHeaders().add("Access-Control-Allow-Origin", "*");
                
                // 读取HLS播放列表文件
                String playlistContent = loadHlsPlaylist();
                Log.d(TAG, "Serving HLS playlist, content length: " + playlistContent.length() + " bytes");
                response.send(playlistContent);
            }
        });
        
        // HLS片段 - 使用正则表达式路由
        server.get("/hls/.*", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                // 从URL中提取片段名
                String path = request.getPath();
                String segmentName = path.substring(path.lastIndexOf('/') + 1);
                Log.i(TAG, "=== HLS REQUEST ===");
                Log.i(TAG, "Request path: " + path);
                Log.i(TAG, "Extracted segment name: " + segmentName);
                Log.i(TAG, "HLS streamer available: " + (hlsStreamer != null));
                
                // 排除播放列表请求
                if (segmentName.equals("playlist.m3u8")) {
                    Log.i(TAG, "Ignoring playlist.m3u8 request in segment route");
                    response.send("");
                    return;
                }
                
                // 检查是否是片段请求（以.ts结尾）
                if (segmentName.endsWith(".ts")) {
                    Log.i(TAG, "Processing HLS segment request: " + segmentName);
                    
                    if (hlsStreamer != null) {
                        Log.i(TAG, "Checking if segment exists in memory...");
                        boolean hasSegment = hlsStreamer.hasSegment(segmentName);
                        Log.i(TAG, "Segment exists in memory: " + hasSegment);
                        
                        if (hasSegment) {
                            byte[] segmentData = hlsStreamer.getSegmentData(segmentName);
                            Log.i(TAG, "Segment data retrieved: " + (segmentData != null ? "YES" : "NO"));
                            if (segmentData != null) {
                                Log.i(TAG, "Segment data size: " + segmentData.length + " bytes");
                            }
                        }
                    }
                    
                    response.getHeaders().add("Content-Type", "video/mp2t");
                    response.getHeaders().add("Cache-Control", "no-cache");
                    response.getHeaders().add("Access-Control-Allow-Origin", "*");
                    
                    // 读取并返回片段文件
                    byte[] segmentData = loadHlsSegment(segmentName);
                    if (segmentData != null) {
                        Log.i(TAG, "Serving HLS segment: " + segmentName + ", size: " + segmentData.length + " bytes");
                        response.write(new ByteBufferList(ByteBuffer.wrap(segmentData)));
                    } else {
                        Log.w(TAG, "HLS segment not found: " + segmentName);
                        response.send("");
                    }
                } else {
                    Log.w(TAG, "Unknown HLS request: " + segmentName);
                    response.send("");
                }
                Log.i(TAG, "=== HLS REQUEST END ===");
            }
        });
        
        // HLS片段测试接口
        server.get("/test-hls-segment", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.i(TAG, "=== HLS SEGMENT TEST INTERFACE ===");
                
                // 获取查询参数中的片段名
                String segmentName = request.getQuery().getString("segment");
                if (segmentName == null || segmentName.isEmpty()) {
                    segmentName = "segment_037.ts"; // 默认片段
                }
                
                Log.i(TAG, "Testing HLS segment: " + segmentName);
                Log.i(TAG, "HLS streamer available: " + (hlsStreamer != null));
                
                if (hlsStreamer != null) {
                    Log.i(TAG, "Checking if segment exists in memory...");
                    boolean hasSegment = hlsStreamer.hasSegment(segmentName);
                    Log.i(TAG, "Segment exists in memory: " + hasSegment);
                    
                    if (hasSegment) {
                        byte[] segmentData = hlsStreamer.getSegmentData(segmentName);
                        Log.i(TAG, "Segment data retrieved: " + (segmentData != null ? "YES" : "NO"));
                        if (segmentData != null) {
                            Log.i(TAG, "Segment data size: " + segmentData.length + " bytes");
                            
                            // 返回片段数据
                            response.getHeaders().add("Content-Type", "video/mp2t");
                            response.getHeaders().add("Cache-Control", "no-cache");
                            response.getHeaders().add("Access-Control-Allow-Origin", "*");
                            response.getHeaders().add("Content-Length", String.valueOf(segmentData.length));
                            response.write(new ByteBufferList(ByteBuffer.wrap(segmentData)));
                            response.end();
                            Log.i(TAG, "HLS segment served successfully: " + segmentName);
                        } else {
                            Log.w(TAG, "Segment data is null despite hasSegment returning true");
                            response.send("{\"error\":\"segment_data_null\",\"segment\":\"" + segmentName + "\"}");
                        }
                    } else {
                        Log.w(TAG, "HLS segment not found in memory: " + segmentName);
                        // 显示当前内存中的所有片段
                        String[] availableSegments = hlsStreamer.getAvailableSegments();
                        String segmentList = String.join(", ", availableSegments);
                        Log.i(TAG, "Available segments in memory: " + segmentList);
                        response.send("{\"error\":\"segment_not_found\",\"segment\":\"" + segmentName + "\",\"available_segments\":[\"" + segmentList + "\"]}");
                    }
                } else {
                    Log.w(TAG, "HLS streamer is null");
                    response.send("{\"error\":\"hls_streamer_null\"}");
                }
                
                Log.i(TAG, "=== HLS SEGMENT TEST INTERFACE END ===");
            }
        });
        
        // 测试页面
        server.get("/test", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.d(TAG, "Test page requested by client");
                response.getHeaders().add("Content-Type", "text/html; charset=UTF-8");
                response.send(loadTestPage());
            }
        });
        
        // ExoPlayer测试页面
        server.get("/exoplayer", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.d(TAG, "ExoPlayer test page requested by client");
                response.getHeaders().add("Content-Type", "text/html; charset=UTF-8");
                response.send(loadExoPlayerTestPage());
            }
        });
        
        // 状态接口
        server.get("/status", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.d(TAG, "Status requested by client");
                response.send("{\"status\":\"running\",\"port\":" + port + ",\"ip\":\"" + getLocalIpAddress() + "\"}");
            }
        });
        
        // HLS片段内存统计接口
        server.get("/hls-stats", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.d(TAG, "HLS statistics requested");
                if (hlsStreamer != null) {
                    String stats = hlsStreamer.getMemoryStats();
                    String[] segments = hlsStreamer.getAvailableSegments();
                    String segmentList = String.join(", ", segments);
                    response.send("{\"status\":\"ok\",\"stats\":\"" + stats + "\",\"segments\":[\"" + segmentList + "\"]}");
                } else {
                    response.send("{\"status\":\"hls_streamer_not_available\"}");
                }
            }
        });
        
        // 测试接口 - 生成测试帧
        server.get("/test-frame", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.d(TAG, "Test frame generation requested");
                if (hlsStreamer != null) {
                    hlsStreamer.generateTestFrame();
                    response.send("{\"status\":\"test_frame_generated\"}");
                } else {
                    response.send("{\"status\":\"hls_streamer_not_available\"}");
                }
            }
        });
        
        // 测试接口 - 检查虚拟显示器状态
        server.get("/check-status", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.d(TAG, "Status check requested");
                // 这里需要访问LiveRecorder，但StreamingServer没有直接引用
                // 我们可以通过其他方式检查
                response.send("{\"status\":\"check_completed\",\"hls_streamer\":\"" + (hlsStreamer != null ? "available" : "null") + "\"}");
            }
        });
        
        // 测试接口 - 触发屏幕更新
        server.get("/trigger-update", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.d(TAG, "Screen update trigger requested");
                // 发送一个测试帧到HLS
                if (hlsStreamer != null) {
                    hlsStreamer.generateTestFrame();
                    response.send("{\"status\":\"screen_update_triggered\",\"test_frame_sent\":true}");
                } else {
                    response.send("{\"status\":\"hls_streamer_not_available\"}");
                }
            }
        });
        
        // 添加通用404处理器
        server.get(".*", new HttpServerRequestCallback() {
            @Override
            public void onRequest(AsyncHttpServerRequest request, AsyncHttpServerResponse response) {
                Log.w(TAG, "404 - Unmatched request: " + request.getMethod() + " " + request.getPath());
                response.code(404);
                response.send("404 Not Found - Path: " + request.getPath());
            }
        });
        
        Log.i(TAG, "All HTTP routes configured successfully");
    }
    
    private void startMjpegStream(AsyncHttpServerResponse response) {
        new Thread(() -> {
            Log.i(TAG, "Starting MJPEG stream thread for client");
            int frameCount = 0;
            long startTime = System.currentTimeMillis();
            byte[] lastFrame = null;
            
            try {
                // 发送初始边界
                response.write(new ByteBufferList(ByteBuffer.wrap("--frame\r\n".getBytes("UTF-8"))));
                Log.d(TAG, "MJPEG stream initialized, sending initial boundary");
                
                while (response.getSocket().isOpen()) {
                    byte[] frameToSend = null;
                    
                    synchronized (frameLock) {
                        if (currentFrame != null) {
                            frameToSend = currentFrame.clone(); // 复制帧数据避免并发问题
                        }
                    }
                    
                    if (frameToSend != null && !java.util.Arrays.equals(frameToSend, lastFrame)) {
                        try {
                            // 发送MJPEG帧
                            response.write(new ByteBufferList(ByteBuffer.wrap("--frame\r\n".getBytes("UTF-8"))));
                            response.write(new ByteBufferList(ByteBuffer.wrap("Content-Type: image/jpeg\r\n".getBytes("UTF-8"))));
                            response.write(new ByteBufferList(ByteBuffer.wrap(("Content-Length: " + frameToSend.length + "\r\n\r\n").getBytes("UTF-8"))));
                            response.write(new ByteBufferList(ByteBuffer.wrap(frameToSend)));
                            response.write(new ByteBufferList(ByteBuffer.wrap("\r\n".getBytes("UTF-8"))));
                            
                            lastFrame = frameToSend;
                            frameCount++;
                            
                            if (frameCount % 30 == 0) { // 每30帧记录一次统计
                                long elapsed = System.currentTimeMillis() - startTime;
                                double fps = (frameCount * 1000.0) / elapsed;
                                Log.d(TAG, "MJPEG stream stats - Frames sent: " + frameCount + 
                                      ", Elapsed: " + elapsed + "ms, Avg FPS: " + String.format("%.2f", fps));
                            }
                        } catch (Exception e) {
                            Log.e(TAG, "Error sending MJPEG frame", e);
                            break;
                        }
                    } else {
                        // 控制日志输出频率
                        long currentTime = System.currentTimeMillis();
                        if (currentTime - lastLogTime >= LOG_INTERVAL_MS) {
                            Log.d(TAG, "No new frame data available, waiting... (count: " + noFrameCount + ")");
                            lastLogTime = currentTime;
                            noFrameCount = 0;
                        }
                        noFrameCount++;
                    }
                    
                    // 控制帧率，约60fps
                    if (frameToSend != null) {
                        Thread.sleep(16); // 16ms = 60fps
                    } else {
                        Thread.sleep(1); // 没有新帧时减少等待时间
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Error in MJPEG stream", e);
            } finally {
                long totalTime = System.currentTimeMillis() - startTime;
                Log.i(TAG, "MJPEG stream ended - Total frames: " + frameCount + 
                      ", Duration: " + totalTime + "ms, Avg FPS: " + 
                      String.format("%.2f", (frameCount * 1000.0) / totalTime));
            }
        }).start();
    }
    
    public void updateFrame(byte[] frameData) {
        synchronized (frameLock) {
            currentFrame = frameData;
            // 控制日志输出频率
            long currentTime = System.currentTimeMillis();
            if (currentTime - lastLogTime >= LOG_INTERVAL_MS) {
                Log.d(TAG, "Frame updated, size: " + (frameData != null ? frameData.length : 0) + " bytes");
                lastLogTime = currentTime;
            }
        }
        
        // 同时更新HLS流
        if (hlsStreamer != null && frameData != null) {
            hlsStreamer.updateFrame(frameData);
            // 控制日志输出频率
            long currentTime = System.currentTimeMillis();
            if (currentTime - lastLogTime >= LOG_INTERVAL_MS) {
                Log.d(TAG, "Frame sent to HLS streamer, size: " + frameData.length + " bytes");
                lastLogTime = currentTime;
            }
        }
    }
    
    private String loadWebInterface() {
        try {
            InputStream inputStream = context.getAssets().open("web_interface.html");
            BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, "UTF-8"));
            StringBuilder stringBuilder = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                stringBuilder.append(line).append("\n");
            }
            reader.close();
            inputStream.close();
            return stringBuilder.toString();
        } catch (IOException e) {
            Log.e(TAG, "Error loading web interface", e);
            return getDefaultWebInterface();
        }
    }
    
    private String loadTestPage() {
        try {
            InputStream inputStream = context.getAssets().open("test_stream.html");
            BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, "UTF-8"));
            StringBuilder stringBuilder = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                stringBuilder.append(line).append("\n");
            }
            reader.close();
            inputStream.close();
            return stringBuilder.toString();
        } catch (IOException e) {
            Log.e(TAG, "Error loading test page", e);
            return getDefaultTestPage();
        }
    }
    
    private String loadExoPlayerTestPage() {
        try {
            InputStream inputStream = context.getAssets().open("exoplayer_test.html");
            BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, "UTF-8"));
            StringBuilder stringBuilder = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                stringBuilder.append(line).append("\n");
            }
            reader.close();
            inputStream.close();
            return stringBuilder.toString();
        } catch (IOException e) {
            Log.e(TAG, "Error loading ExoPlayer test page", e);
            return getDefaultExoPlayerTestPage();
        }
    }
    
    private String getDefaultTestPage() {
        return "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<head><title>Stream Test</title></head>\n" +
                "<body>\n" +
                "    <h1>Stream Test</h1>\n" +
                "    <p>Test page failed to load. Testing direct stream:</p>\n" +
                "    <img src=\"/stream\" alt=\"Live Stream\" style=\"max-width: 100%;\" />\n" +
                "</body>\n" +
                "</html>";
    }
    
    private String getDefaultExoPlayerTestPage() {
        return "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<head><title>ExoPlayer Test</title></head>\n" +
                "<body>\n" +
                "    <h1>ExoPlayer HLS Test</h1>\n" +
                "    <p>ExoPlayer test page failed to load. Testing HLS stream:</p>\n" +
                "    <video width=\"640\" height=\"360\" controls>\n" +
                "        <source src=\"/hls/playlist.m3u8\" type=\"application/vnd.apple.mpegurl\">\n" +
                "        Your browser does not support HLS.\n" +
                "    </video>\n" +
                "</body>\n" +
                "</html>";
    }
    
    private String getDefaultWebInterface() {
        return "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<head>\n" +
                "    <title>Android Screen Recorder Live Stream</title>\n" +
                "    <meta charset=\"UTF-8\">\n" +
                "</head>\n" +
                "<body>\n" +
                "    <h1>📱 Android Screen Recorder Live Stream</h1>\n" +
                "    <p>直播地址: <a href=\"/stream\">http://" + getLocalIpAddress() + ":" + port + "/stream</a></p>\n" +
                "    <img src=\"/stream\" alt=\"Live Stream\" style=\"max-width: 100%;\" />\n" +
                "</body>\n" +
                "</html>";
    }
    
    private String loadHlsPlaylist() {
        try {
            // 优先从内存中获取播放列表
            if (hlsStreamer != null && hlsStreamer.hasPlaylist()) {
                String playlistContent = hlsStreamer.getPlaylistContent();
                Log.d(TAG, "HLS playlist loaded from memory, content length: " + playlistContent.length() + " bytes");
                return playlistContent;
            }
            
            // 如果内存中没有，尝试从文件读取
            File playlistFile = new File(hlsStreamer.getPlaylistPath());
            if (playlistFile.exists()) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(
                        new java.io.FileInputStream(playlistFile), "UTF-8"));
                StringBuilder content = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    content.append(line).append("\n");
                }
                reader.close();
                Log.d(TAG, "HLS playlist loaded from file, content length: " + content.length() + " bytes");
                return content.toString();
            }
        } catch (Exception e) {
            Log.e(TAG, "Error loading HLS playlist", e);
        }
        
        // 返回默认播放列表
        Log.w(TAG, "Using default HLS playlist");
        return "#EXTM3U\n" +
                "#EXT-X-VERSION:3\n" +
                "#EXT-X-TARGETDURATION:2\n" +
                "#EXT-X-MEDIA-SEQUENCE:0\n" +
                "#EXTINF:2.0,\n" +
                "segment_000.ts\n" +
                "#EXT-X-ENDLIST\n";
    }
    
    private byte[] loadHlsSegment(String segmentName) {
        Log.i(TAG, "=== loadHlsSegment called ===");
        Log.i(TAG, "Segment name: " + segmentName);
        Log.i(TAG, "HLS streamer: " + (hlsStreamer != null ? "Available" : "NULL"));
        
        try {
            if (hlsStreamer == null) {
                Log.w(TAG, "HLS streamer is null, cannot load segment");
                return null;
            }
            
            Log.i(TAG, "Checking if segment exists in memory...");
            boolean hasSegment = hlsStreamer.hasSegment(segmentName);
            Log.i(TAG, "Segment exists: " + hasSegment);
            
            if (hasSegment) {
                Log.i(TAG, "Getting segment data from memory...");
                byte[] data = hlsStreamer.getSegmentData(segmentName);
                Log.i(TAG, "Segment data: " + (data != null ? "Retrieved" : "NULL"));
                if (data != null) {
                    Log.i(TAG, "Segment data size: " + data.length + " bytes");
                    Log.i(TAG, "Loaded HLS segment from memory: " + segmentName + " (size: " + data.length + " bytes)");
                    return data;
                } else {
                    Log.w(TAG, "Segment data is null despite hasSegment returning true");
                }
            } else {
                Log.w(TAG, "HLS segment not found in memory: " + segmentName);
                // 显示当前内存中的所有片段
                String[] availableSegments = hlsStreamer.getAvailableSegments();
                Log.i(TAG, "Available segments in memory: " + String.join(", ", availableSegments));
            }
        } catch (Exception e) {
            Log.e(TAG, "Error loading HLS segment: " + segmentName, e);
        }
        
        Log.i(TAG, "=== loadHlsSegment returning null ===");
        return null;
    }
    
}
