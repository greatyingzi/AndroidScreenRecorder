package com.icu.simple;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class LiveRecorder {
    private static final String TAG = "LiveRecorder";
    
    private MediaProjection mediaProjection;
    private MediaRecorder mediaRecorder;
    private ImageReader imageReader;
    private android.hardware.display.VirtualDisplay virtualDisplay;
    private Handler mainHandler;
    private Handler backgroundHandler;
    
    private int width;
    private int height;
    private int dpi;
    private Activity activity;
    
    private AtomicBoolean isRecording = new AtomicBoolean(false);
    private StreamingServer streamingServer;
    
    // 帧率控制 - 调整到60 FPS
    private static final int TARGET_FPS = 60; // 目标60 FPS
    private static final long FRAME_INTERVAL_MS = 1000 / TARGET_FPS;
    private long lastFrameTime = 0;
    
    // 帧统计
    private int totalFramesProcessed = 0;
    private int totalFramesSkipped = 0;
    
    // 动态帧率调整
    private long lastFrameInterval = FRAME_INTERVAL_MS;
    private int consecutiveSkips = 0;
    
    // 强制帧生成定时器
    private Handler frameTimerHandler;
    private Runnable frameTimerRunnable;
    private static final long FORCE_FRAME_INTERVAL_MS = 16; // 每16ms强制生成一帧 (约60 FPS)
    
    // 存储最后处理的帧数据
    private byte[] lastProcessedFrame = null;
    
    // 帧率统计检测器
    private long fpsStartTime = 0;
    private int fpsFrameCount = 0;
    private long lastFpsReportTime = 0;
    private static final long FPS_REPORT_INTERVAL_MS = 5000; // 每5秒报告一次FPS
    private double currentFPS = 0.0;
    private double averageFPS = 0.0;
    private int fpsReportCount = 0;
    
    // 帧序列录制功能（用于验证录屏效果）
    private String frameOutputDir;
    private AtomicBoolean isFrameRecording = new AtomicBoolean(false);
    private AtomicInteger frameCount = new AtomicInteger(0);
    private long frameRecordingStartTime = 0;
    
    
    public LiveRecorder(Activity activity) {
        this.activity = activity;
        this.mainHandler = new Handler(Looper.getMainLooper());
        
        // 创建后台线程用于图像处理
        HandlerThread backgroundThread = new HandlerThread("LiveRecorderBackground");
        backgroundThread.start();
        this.backgroundHandler = new Handler(backgroundThread.getLooper());
        
        // 创建帧定时器线程
        HandlerThread frameTimerThread = new HandlerThread("FrameTimer");
        frameTimerThread.start();
        this.frameTimerHandler = new Handler(frameTimerThread.getLooper());
        
        // 延迟初始化显示参数，等到Activity完全初始化后再调用
        // initDisplayParams(); // 移除这里的调用
    }
    
    private void initDisplayParams() {
        DisplayMetrics metric = new DisplayMetrics();
        activity.getWindowManager().getDefaultDisplay().getMetrics(metric);
        width = metric.widthPixels;
        height = metric.heightPixels;
        dpi = metric.densityDpi;
        
        Log.i(TAG, "Display params: " + width + "x" + height + " @ " + dpi + "dpi");
    }
    
    private void initMediaRecorder() {
        Log.d(TAG, "Initializing MediaRecorder for live streaming");
        mediaRecorder = new MediaRecorder();
        
        // 设置音频源
        mediaRecorder.setAudioSource(MediaRecorder.AudioSource.MIC);
        
        // 设置视频源为Surface
        mediaRecorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
        
        // 设置输出格式 - 使用MP4格式
        mediaRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        
        // 设置视频参数
        mediaRecorder.setVideoSize(width, height);
        mediaRecorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
        mediaRecorder.setVideoEncodingBitRate(5 * 1024 * 1024); // 5Mbps
        mediaRecorder.setVideoFrameRate(15); // 15 FPS
        
        // 设置音频参数
        mediaRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
        
        // 设置输出文件 - 临时文件，用于获取Surface
        String tempPath = activity.getCacheDir() + "/temp_live_stream.mp4";
        mediaRecorder.setOutputFile(tempPath);
        
        try {
            mediaRecorder.prepare();
            Log.i(TAG, "MediaRecorder prepared successfully");
            Log.d(TAG, "MediaRecorder surface: " + (mediaRecorder.getSurface() != null ? "Available" : "NULL"));
        } catch (Exception e) {
            Log.e(TAG, "Error preparing MediaRecorder", e);
            mediaRecorder = null;
        }
    }
    
    public void initRecorder(MediaProjection mediaProjection) {
        Log.i(TAG, "initRecorder called with MediaProjection: " + (mediaProjection != null ? "Available" : "NULL"));
        this.mediaProjection = mediaProjection;
        
        // 在第一次初始化时获取显示参数
        if (width == 0 || height == 0) {
            Log.d(TAG, "Initializing display params for first time");
            initDisplayParams();
        } else {
            Log.d(TAG, "Display params already initialized: " + width + "x" + height + "@" + dpi + "dpi");
        }
        
        // 为Android 14+注册MediaProjection回调 - 参考Recorder.java的实现
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mediaProjection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    Log.d(TAG, "MediaProjection stopped");
                    // 清理资源 - 参考Recorder.java的处理方式
                    if (isRecording.get()) {
                        stopRecording();
                    }
                }
            }, new Handler());  // 使用new Handler()而不是mainHandler
        }
        
        // 创建ImageReader用于捕获屏幕帧 - 用于推流
        Log.d(TAG, "Creating ImageReader with size: " + width + "x" + height);
        // 使用RGBA_8888格式进行屏幕捕获（与VirtualDisplay输出格式匹配）
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 5);
        
        // 设置图像可用监听器 - 用于推流
        imageReader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override
            public void onImageAvailable(ImageReader reader) {
                Log.d(TAG, "ImageReader callback triggered - isRecording: " + isRecording.get());
                if (isRecording.get()) {
                    processFrame(reader);
                } else {
                    Log.w(TAG, "ImageReader callback received but recording is not active");
                }
            }
        }, backgroundHandler);
        
        Log.d(TAG, "ImageReader created and listener set");
        
        // 注意：VirtualDisplay 将在 startRecording() 中创建，而不是在 initRecorder() 中
        // 这样可以确保在正确的时机创建和启动录制
        Log.d(TAG, "VirtualDisplay will be created in startRecording() method");
        
        Log.i(TAG, "LiveRecorder initialized successfully");
        Log.i(TAG, "Display resolution: " + width + "x" + height + "@" + dpi + "dpi");
        Log.i(TAG, "MediaRecorder configured for live streaming");
    }
    
    
    public boolean startRecording() {
        Log.i(TAG, "Attempting to start live recording...");
        Log.d(TAG, "MediaProjection status: " + (mediaProjection != null ? "Available" : "NULL"));
        Log.d(TAG, "Current recording status: " + isRecording.get());
        Log.d(TAG, "ImageReader status: " + (imageReader != null ? "Available" : "NULL"));
        Log.d(TAG, "Display params: " + width + "x" + height + "@" + dpi + "dpi");
        
        if (mediaProjection == null || isRecording.get()) {
            Log.w(TAG, "Cannot start recording: mediaProjection=" + (mediaProjection != null) + 
                  ", isRecording=" + isRecording.get());
            return false;
        }
        
        if (imageReader == null) {
            Log.e(TAG, "ImageReader is null, cannot start streaming");
            return false;
        }
        
        // 创建VirtualDisplay - 参考Recorder.java的实现
        try {
            Log.d(TAG, "Creating virtual display with params: " + width + "x" + height + "@" + dpi + "dpi");
            Log.d(TAG, "ImageReader surface: " + (imageReader.getSurface() != null ? "Available" : "NULL"));
            
            // 使用ImageReader的Surface创建VirtualDisplay - 专注于推流
            virtualDisplay = mediaProjection.createVirtualDisplay(
                    "LiveScreenCapture",  // 名称
                    width, height, dpi,   // 尺寸和DPI
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,  // 标志
                    imageReader.getSurface(),  // 使用ImageReader的Surface
                    null, null  // Callback和Handler
            );
            
            if (virtualDisplay != null) {
                Log.i(TAG, "Virtual display created successfully");
                Log.d(TAG, "Virtual display surface: " + (virtualDisplay.getSurface() != null ? "Available" : "NULL"));
                Log.d(TAG, "Virtual display name: " + virtualDisplay.getDisplay().getName());
                Log.d(TAG, "Virtual display display ID: " + virtualDisplay.getDisplay().getDisplayId());
                Log.d(TAG, "Virtual display state: " + virtualDisplay.getDisplay().getState());
            } else {
                Log.e(TAG, "Virtual display creation failed - returned null");
                return false;
            }
        } catch (Exception e) {
            Log.e(TAG, "Error creating virtual display", e);
            virtualDisplay = null;
            return false;
        }
        
        // 启动流媒体服务器
        Log.d(TAG, "Starting streaming server...");
        streamingServer = new StreamingServer(activity);
        if (!streamingServer.start()) {
            Log.e(TAG, "Failed to start streaming server");
            return false;
        }
        
        
        isRecording.set(true);
        lastFrameTime = System.currentTimeMillis();
        
        // 初始化帧率统计
        initFpsStatistics();
        
        // 启动强制帧生成定时器
        startForceFrameTimer();
        
        // 启动帧序列录制
        startFrameRecording();
        
        Log.i(TAG, "Live streaming started successfully");
        Log.i(TAG, "Streaming server running on: http://" + streamingServer.getLocalIpAddress() + ":" + streamingServer.getPort());
        Log.i(TAG, "MJPEG stream URL: http://" + streamingServer.getLocalIpAddress() + ":" + streamingServer.getPort() + "/stream");
        Log.i(TAG, "HLS stream URL: http://" + streamingServer.getLocalIpAddress() + ":" + streamingServer.getPort() + "/hls/playlist.m3u8");
        Log.i(TAG, "ImageReader-based live streaming active");
        Log.d(TAG, "ImageReader surface: " + (imageReader.getSurface() != null ? "Available" : "NULL"));
        
        return true;
    }
    
    public void stopRecording() {
        if (!isRecording.get()) {
            return;
        }
        
        isRecording.set(false);
        
        // 停止强制帧生成定时器
        stopForceFrameTimer();
        
        // 停止帧序列录制
        stopFrameRecording();
        
        // 停止流媒体服务器
        if (streamingServer != null) {
            streamingServer.stop();
            streamingServer = null;
        }
        
        // 清理资源 - 参考Recorder.java的实现
        if (virtualDisplay != null) {
            virtualDisplay.release();
            virtualDisplay = null;
            Log.d(TAG, "Virtual display released");
        }
        
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
            Log.d(TAG, "ImageReader closed");
        }
        
        // 注意：不调用mediaProjection.stop()，让系统管理MediaProjection的生命周期
        // 参考Recorder.java中的注释：//    mediaProjection.stop();
        
        Log.i(TAG, "Live streaming stopped successfully");
        Log.i(TAG, "All resources cleaned up");
    }
    
    public boolean isRecording() {
        return isRecording.get();
    }
    
    public StreamingServer getStreamingServer() {
        return streamingServer;
    }
    
    private void processFrame(ImageReader reader) {
        long currentTime = System.currentTimeMillis();
        long actualInterval = currentTime - lastFrameTime;
        
        totalFramesProcessed++;
        
        // 更新帧率统计
        updateFpsStatistics(currentTime, actualInterval);
        
        lastFrameTime = currentTime;
        
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image != null) {
                Log.v(TAG, "ImageReader frame acquired: " + image.getWidth() + "x" + image.getHeight() + 
                  ", format: " + image.getFormat() + ", timestamp: " + image.getTimestamp());
            
            // 将Image转换为JPEG字节数组
            long startTime = System.currentTimeMillis();
            byte[] jpegData = convertImageToJpeg(image);
            long conversionTime = System.currentTimeMillis() - startTime;
            
            if (jpegData != null && streamingServer != null) {
                    // 保存最后处理的帧
                    lastProcessedFrame = jpegData;
                    
                    // 保存帧到文件（用于验证录屏效果）
                    saveFrameToFile(jpegData);
                    
                streamingServer.updateFrame(jpegData);
                Log.i(TAG, "Frame processed and sent to server - Size: " + jpegData.length + 
                      " bytes, Conversion time: " + conversionTime + "ms, Total processed: " + totalFramesProcessed);
            } else {
                Log.w(TAG, "Failed to send frame - JPEG data: " + (jpegData != null) + 
                      ", Server: " + (streamingServer != null) + ", Conversion time: " + conversionTime + "ms");
            }
            } else {
                Log.w(TAG, "No new image available from ImageReader");
            }
        } catch (Exception e) {
            Log.e(TAG, "Error processing frame", e);
        } finally {
            if (image != null) {
                try {
                    image.close();
                } catch (Exception e) {
                    Log.e(TAG, "Error releasing image resource", e);
                }
            }
        }
    }
    
    private void startForceFrameTimer() {
        Log.i(TAG, "Starting force frame timer with interval: " + FORCE_FRAME_INTERVAL_MS + "ms");
        
        frameTimerRunnable = new Runnable() {
            @Override
            public void run() {
                if (isRecording.get() && imageReader != null) {
                    // 强制触发屏幕更新
                    forceScreenUpdate();
                    
                    // 调度下一次执行
                    frameTimerHandler.postDelayed(this, FORCE_FRAME_INTERVAL_MS);
                }
            }
        };
        
        frameTimerHandler.post(frameTimerRunnable);
    }
    
    private void stopForceFrameTimer() {
        Log.i(TAG, "Stopping force frame timer");
        if (frameTimerRunnable != null) {
            frameTimerHandler.removeCallbacks(frameTimerRunnable);
            frameTimerRunnable = null;
        }
    }
    
    private void forceScreenUpdate() {
        // 由于ImageReader只在屏幕变化时产生帧，我们需要采用不同的策略
        // 方案1：重复发送最后一帧
        if (streamingServer != null && lastProcessedFrame != null) {
            Log.v(TAG, "Sending last frame for continuous stream");
            streamingServer.updateFrame(lastProcessedFrame);
            
            // 更新帧率统计（强制帧）
            long currentTime = System.currentTimeMillis();
            updateFpsStatistics(currentTime, FORCE_FRAME_INTERVAL_MS);
        } else {
            Log.v(TAG, "No last frame available for continuous stream");
        }
    }
    
    private void initFpsStatistics() {
        fpsStartTime = System.currentTimeMillis();
        fpsFrameCount = 0;
        lastFpsReportTime = fpsStartTime;
        currentFPS = 0.0;
        averageFPS = 0.0;
        fpsReportCount = 0;
        Log.i(TAG, "FPS Statistics initialized - Target FPS: " + TARGET_FPS);
    }
    
    private void updateFpsStatistics(long currentTime, long frameInterval) {
        fpsFrameCount++;
        
        // 计算当前FPS
        if (frameInterval > 0) {
            currentFPS = 1000.0 / frameInterval;
        }
        
        // 每5秒报告一次FPS统计
        if (currentTime - lastFpsReportTime >= FPS_REPORT_INTERVAL_MS) {
            long elapsedTime = currentTime - fpsStartTime;
            double actualFPS = (fpsFrameCount * 1000.0) / elapsedTime;
            averageFPS = (averageFPS * fpsReportCount + actualFPS) / (fpsReportCount + 1);
            fpsReportCount++;
            
            Log.i(TAG, "=== FPS STATISTICS REPORT ===");
            Log.i(TAG, "Target FPS: " + TARGET_FPS);
            Log.i(TAG, "Current FPS: " + String.format("%.2f", currentFPS));
            Log.i(TAG, "Average FPS: " + String.format("%.2f", actualFPS));
            Log.i(TAG, "Overall Average FPS: " + String.format("%.2f", averageFPS));
            Log.i(TAG, "Total Frames: " + fpsFrameCount);
            Log.i(TAG, "Elapsed Time: " + elapsedTime + "ms");
            Log.i(TAG, "Frame Interval: " + frameInterval + "ms");
            Log.i(TAG, "FPS Efficiency: " + String.format("%.1f", (actualFPS / TARGET_FPS * 100)) + "%");
            Log.i(TAG, "=============================");
            
            lastFpsReportTime = currentTime;
        }
    }
    
    public void getFpsStatistics() {
        long currentTime = System.currentTimeMillis();
        long elapsedTime = currentTime - fpsStartTime;
        double actualFPS = (fpsFrameCount * 1000.0) / elapsedTime;
        
        Log.i(TAG, "=== CURRENT FPS STATISTICS ===");
        Log.i(TAG, "Target FPS: " + TARGET_FPS);
        Log.i(TAG, "Current FPS: " + String.format("%.2f", currentFPS));
        Log.i(TAG, "Average FPS: " + String.format("%.2f", actualFPS));
        Log.i(TAG, "Overall Average FPS: " + String.format("%.2f", averageFPS));
        Log.i(TAG, "Total Frames: " + fpsFrameCount);
        Log.i(TAG, "Elapsed Time: " + elapsedTime + "ms");
        Log.i(TAG, "FPS Efficiency: " + String.format("%.1f", (actualFPS / TARGET_FPS * 100)) + "%");
        Log.i(TAG, "==============================");
    }
    
    private void startFrameRecording() {
        try {
            // 使用标准的Download目录
            File downloadDir = new File("/sdcard/Download");
            if (!downloadDir.exists()) {
                downloadDir.mkdirs();
            }
            
            // 使用简单的英文时间戳格式
            String timestamp = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss").format(new java.util.Date());
            frameOutputDir = new File(downloadDir, "screen_frames_" + timestamp).getAbsolutePath();
            
            File frameDir = new File(frameOutputDir);
            if (!frameDir.exists()) {
                frameDir.mkdirs();
            }
            
            isFrameRecording.set(true);
            frameCount.set(0);
            frameRecordingStartTime = System.currentTimeMillis();
            
            Log.i(TAG, "Frame recording started successfully");
            Log.i(TAG, "Frame output directory: " + frameOutputDir);
            Log.i(TAG, "Frames will be saved as JPEG files for verification");
            
        } catch (Exception e) {
            Log.e(TAG, "Error starting frame recording", e);
            isFrameRecording.set(false);
        }
    }
    
    private void stopFrameRecording() {
        if (!isFrameRecording.get()) {
            return;
        }
        
        try {
            long recordingDuration = System.currentTimeMillis() - frameRecordingStartTime;
            double actualFPS = (frameCount.get() * 1000.0) / recordingDuration;
            
            isFrameRecording.set(false);
            
            Log.i(TAG, "Frame recording stopped successfully");
            Log.i(TAG, "Frame output directory: " + frameOutputDir);
            Log.i(TAG, "Total frames saved: " + frameCount.get());
            Log.i(TAG, "Recording duration: " + recordingDuration + "ms");
            Log.i(TAG, "Average FPS: " + String.format("%.2f", actualFPS));
            Log.i(TAG, "You can use ffmpeg to convert frames to MP4:");
            Log.i(TAG, "ffmpeg -framerate " + String.format("%.2f", actualFPS) + " -i \"" + frameOutputDir + "/frame_%06d.jpg\" -c:v libx264 -pix_fmt yuv420p output.mp4");
            
        } catch (Exception e) {
            Log.e(TAG, "Error stopping frame recording", e);
        }
    }
    
    private void saveFrameToFile(byte[] jpegData) {
        if (!isFrameRecording.get() || jpegData == null) {
            Log.w(TAG, "Frame recording not active or jpeg data is null");
            return;
        }
        
        try {
            // 每10帧保存一次，减少I/O操作
            if (frameCount.get() % 10 == 0) {
                String fileName = String.format("frame_%06d.jpg", frameCount.get());
                File frameFile = new File(frameOutputDir, fileName);
                
                Log.d(TAG, "Saving frame: " + fileName + ", Data size: " + jpegData.length + " bytes");
                Log.d(TAG, "Output path: " + frameFile.getAbsolutePath());
                
                FileOutputStream fos = new FileOutputStream(frameFile);
                fos.write(jpegData);
                fos.flush(); // 确保数据写入
                fos.close();
                
                // 验证文件是否成功写入
                if (frameFile.exists() && frameFile.length() > 0) {
                    Log.d(TAG, "Frame saved successfully: " + fileName + " (size: " + frameFile.length() + " bytes)");
                } else {
                    Log.e(TAG, "Frame save failed: " + fileName + " (exists: " + frameFile.exists() + ", size: " + frameFile.length() + ")");
                }
                
                if (frameCount.get() % 50 == 0) {
                    Log.i(TAG, "Frame save progress: " + fileName + " (total: " + frameCount.get() + ")");
                }
            }
            
            frameCount.incrementAndGet();
            
        } catch (Exception e) {
            Log.e(TAG, "Error saving frame to file", e);
            e.printStackTrace();
        }
    }
    
    private byte[] convertImageToJpeg(Image image) {
        try {
            // 获取图像数据
            Image.Plane[] planes = image.getPlanes();
            if (planes == null || planes.length == 0) {
                Log.e(TAG, "Image has no planes");
                return null;
            }
            
            ByteBuffer buffer = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            int rowPadding = rowStride - pixelStride * image.getWidth();
            
            Log.d(TAG, "Image conversion - Image size: " + image.getWidth() + "x" + image.getHeight() +
                  ", Pixel stride: " + pixelStride + ", Row stride: " + rowStride + ", Row padding: " + rowPadding);
            
            // 创建ARGB_8888格式的Bitmap（与ImageReader格式匹配）
            Bitmap bitmap = Bitmap.createBitmap(
                    image.getWidth(),  // 使用实际图像宽度
                    image.getHeight(), // 使用实际图像高度
                    Bitmap.Config.ARGB_8888  // 与ImageReader格式匹配
            );
            
            // 直接复制像素数据（RGBA_8888格式）
            if (rowPadding == 0) {
                // 没有行填充，直接复制
                bitmap.copyPixelsFromBuffer(buffer);
            } else {
                // 有行填充，需要逐行复制
                int[] pixels = new int[image.getWidth() * image.getHeight()];
                buffer.rewind();
                
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        int pixelIndex = y * image.getWidth() + x;
                        int bufferIndex = y * rowStride + x * pixelStride;
                        
                        if (bufferIndex + 3 < buffer.limit()) {
                            // RGBA_8888格式，每个像素4字节
                            byte r = buffer.get(bufferIndex);
                            byte g = buffer.get(bufferIndex + 1);
                            byte b = buffer.get(bufferIndex + 2);
                            byte a = buffer.get(bufferIndex + 3);
                            
                            // 转换为ARGB格式
                            pixels[pixelIndex] = (a & 0xFF) << 24 | (r & 0xFF) << 16 | (g & 0xFF) << 8 | (b & 0xFF);
                        }
                    }
                }
                
                bitmap.setPixels(pixels, 0, image.getWidth(), 0, 0, image.getWidth(), image.getHeight());
            }
            
            Log.d(TAG, "Bitmap created: " + bitmap.getWidth() + "x" + bitmap.getHeight() + 
                  ", Config: " + bitmap.getConfig());
            
            // 转换为JPEG - 降低质量以提高速度
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            boolean compressResult = bitmap.compress(Bitmap.CompressFormat.JPEG, 50, outputStream);
            byte[] jpegData = outputStream.toByteArray();
            
            Log.d(TAG, "JPEG compression - Result: " + compressResult + 
                  ", Output size: " + jpegData.length + " bytes");
            
            // 回收Bitmap
            bitmap.recycle();
            outputStream.close();
            
            return jpegData;
            
        } catch (Exception e) {
            Log.e(TAG, "Error converting image to JPEG", e);
            return null;
        }
    }
    
    
    
    public String getStreamUrl() {
        if (streamingServer != null && streamingServer.isRunning()) {
            return "http://" + streamingServer.getLocalIpAddress() + ":" + streamingServer.getPort();
        }
        return null;
    }
    
    public String getMjpegStreamUrl() {
        if (streamingServer != null && streamingServer.isRunning()) {
            return "http://" + streamingServer.getLocalIpAddress() + ":" + streamingServer.getPort() + "/stream";
        }
        return null;
    }
    
    // 测试方法：检查虚拟显示器状态
    public void checkVirtualDisplayStatus() {
        Log.i(TAG, "Virtual display status check:");
        Log.i(TAG, "  - Virtual display: " + (virtualDisplay != null ? "Available" : "NULL"));
        Log.i(TAG, "  - MediaProjection: " + (mediaProjection != null ? "Available" : "NULL"));
        Log.i(TAG, "  - ImageReader: " + (imageReader != null ? "Available" : "NULL"));
        Log.i(TAG, "  - ImageReader surface: " + (imageReader != null && imageReader.getSurface() != null ? "Available" : "NULL"));
        Log.i(TAG, "  - Is recording: " + isRecording.get());
        
        if (virtualDisplay != null) {
            Log.i(TAG, "  - Virtual display surface: " + (virtualDisplay.getSurface() != null ? "Available" : "NULL"));
        }
    }
    
    // 获取帧统计信息
    public void getFrameStatistics() {
        Log.i(TAG, "Frame Statistics:");
        Log.i(TAG, "  - Total frames processed: " + totalFramesProcessed);
        Log.i(TAG, "  - Total frames skipped: " + totalFramesSkipped);
        Log.i(TAG, "  - Target FPS: " + TARGET_FPS);
        Log.i(TAG, "  - Frame interval: " + FRAME_INTERVAL_MS + "ms");
        
        if (totalFramesProcessed > 0) {
            double skipRate = (double) totalFramesSkipped / (totalFramesProcessed + totalFramesSkipped) * 100;
            Log.i(TAG, "  - Frame skip rate: " + String.format("%.2f", skipRate) + "%");
        }
    }
    
    // 测试方法：强制触发屏幕更新
    public void triggerScreenUpdate() {
        Log.i(TAG, "Attempting to trigger screen update...");
        if (virtualDisplay != null && virtualDisplay.getSurface() != null) {
            Log.i(TAG, "Virtual display surface is available, screen should be captured");
        } else {
            Log.w(TAG, "Virtual display or surface is not available");
        }
        
        // 检查ImageReader状态
        if (imageReader != null) {
            try {
                Log.d(TAG, "ImageReader max images: " + imageReader.getMaxImages());
                Log.d(TAG, "ImageReader format: " + imageReader.getImageFormat());
                Log.d(TAG, "ImageReader surface: " + (imageReader.getSurface() != null ? "Available" : "NULL"));
                
                // 尝试获取最新图像来测试ImageReader是否工作
                Image testImage = imageReader.acquireLatestImage();
                if (testImage != null) {
                    Log.i(TAG, "ImageReader is working - got test image: " + testImage.getWidth() + "x" + testImage.getHeight());
                    testImage.close();
                } else {
                    Log.w(TAG, "ImageReader is not producing images - may be blocked or not receiving data");
                }
            } catch (Exception e) {
                Log.e(TAG, "Error accessing ImageReader", e);
            }
        }
    }
}
