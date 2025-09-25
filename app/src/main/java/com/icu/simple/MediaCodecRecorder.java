package com.icu.simple;

import android.content.Context;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Handler;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

public class MediaCodecRecorder {
    private static final String TAG = "MediaCodecRecorder";
    private static final String MIME_TYPE = "video/avc";
    private static final int VIDEO_WIDTH = 1080;
    private static final int VIDEO_HEIGHT = 1920;
    private static final int BIT_RATE = 12000000; // 12Mbps for 60fps
    private static final int FRAME_RATE = 60;
    private static final int I_FRAME_INTERVAL = 1;
    private static final int TIMEOUT_USEC = 5000; // 减少超时时间
    
    private Context context;
    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private MediaCodec mediaCodec;
    private Surface surface;
    private StreamingServer streamingServer;
    private ExoPlayerHlsStreamer hlsStreamer;
    
    // 显示参数
    private int width;
    private int height;
    private int dpi;
    
    // 状态控制
    private boolean isRecording = false;
    private boolean isInitialized = false;
    
    // 编码线程
    private Thread encodingThread;
    private volatile boolean stopEncoding = false;
    
    // 日志控制
    private long lastLogTime = 0;
    private static final long LOG_INTERVAL_MS = 2000;
    private int frameCount = 0;
    
    // 帧率控制
    private long lastFrameTime = 0;
    private static final long TARGET_FRAME_INTERVAL_MS = 16; // 60fps = 16.67ms per frame
    
    public MediaCodecRecorder(Context context) {
        this.context = context;
        initDisplayParams();
    }
    
    private void initDisplayParams() {
        DisplayMetrics metrics = new DisplayMetrics();
        if (context instanceof android.app.Activity) {
            ((android.app.Activity) context).getWindowManager().getDefaultDisplay().getMetrics(metrics);
        } else {
            // 使用系统默认参数
            metrics.widthPixels = VIDEO_WIDTH;
            metrics.heightPixels = VIDEO_HEIGHT;
            metrics.densityDpi = 320;
        }
        
        width = metrics.widthPixels;
        height = metrics.heightPixels;
        dpi = metrics.densityDpi;
        
        Log.i(TAG, "Display params: " + width + "x" + height + " @ " + dpi + "dpi");
    }
    
    public void initRecorder(MediaProjection mediaProjection) {
        Log.i(TAG, "initRecorder called with MediaProjection: " + (mediaProjection != null ? "Available" : "NULL"));
        
        if (mediaProjection == null) {
            Log.e(TAG, "MediaProjection is null, cannot initialize recorder");
            return;
        }
        
        this.mediaProjection = mediaProjection;
        
        // 为Android 14+注册MediaProjection回调
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mediaProjection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    Log.d(TAG, "MediaProjection stopped");
                    if (isRecording) {
                        stopRecording();
                    }
                }
            }, new Handler());
        }
        
        // 创建MediaCodec编码器
        try {
            mediaCodec = MediaCodec.createEncoderByType(MIME_TYPE);
            MediaFormat mediaFormat = MediaFormat.createVideoFormat(MIME_TYPE, width, height);
            mediaFormat.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
            mediaFormat.setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE);
            mediaFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            mediaFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL);
            
            mediaCodec.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface = mediaCodec.createInputSurface();
            mediaCodec.start();
            
            Log.i(TAG, "MediaCodec encoder created successfully");
            
        } catch (Exception e) {
            Log.e(TAG, "Error creating MediaCodec encoder", e);
            return;
        }
        
        // 创建VirtualDisplay
        try {
            virtualDisplay = mediaProjection.createVirtualDisplay(
                "MediaCodecRecorder",
                width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null, null
            );
            
            if (virtualDisplay != null) {
                Log.i(TAG, "VirtualDisplay created successfully - Size: " + width + "x" + height + ", DPI: " + dpi);
                isInitialized = true;
            } else {
                Log.e(TAG, "Failed to create VirtualDisplay");
            }
        } catch (Exception e) {
            Log.e(TAG, "Error creating VirtualDisplay", e);
        }
        
        // 创建流媒体服务器
        streamingServer = new StreamingServer(context);
        
        // 创建HLS流处理器
        hlsStreamer = new ExoPlayerHlsStreamer(context);
    }
    
    public boolean startRecording() {
        if (!isInitialized || isRecording) {
            Log.w(TAG, "Cannot start recording: initialized=" + isInitialized + ", recording=" + isRecording);
            return false;
        }
        
        if (!streamingServer.start()) {
            Log.e(TAG, "Failed to start streaming server");
            return false;
        }
        
        // 启动HLS流
        if (hlsStreamer != null) {
            hlsStreamer.startStreaming();
        }
        
        isRecording = true;
        stopEncoding = false;
        
        // 启动编码线程
        encodingThread = new Thread(this::encodingLoop);
        encodingThread.start();
        
        Log.i(TAG, "MediaCodec recording started successfully");
        Log.i(TAG, "Streaming server running on: http://" + streamingServer.getLocalIpAddress() + ":" + streamingServer.getPort());
        
        return true;
    }
    
    public void stopRecording() {
        if (!isRecording) {
            return;
        }
        
        isRecording = false;
        stopEncoding = true;
        
        // 等待编码线程结束
        if (encodingThread != null) {
            try {
                encodingThread.join(1000);
            } catch (InterruptedException e) {
                Log.e(TAG, "Error waiting for encoding thread", e);
            }
            encodingThread = null;
        }
        
        // 停止HLS流
        if (hlsStreamer != null) {
            hlsStreamer.stopStreaming();
            hlsStreamer = null;
        }
        
        // 停止流媒体服务器
        if (streamingServer != null) {
            streamingServer.stop();
            streamingServer = null;
        }
        
        // 停止MediaCodec
        if (mediaCodec != null) {
            try {
                mediaCodec.stop();
                mediaCodec.release();
            } catch (Exception e) {
                Log.e(TAG, "Error stopping MediaCodec", e);
            }
            mediaCodec = null;
        }
        
        // 释放Surface
        if (surface != null) {
            surface.release();
            surface = null;
        }
        
        // 停止VirtualDisplay
        if (virtualDisplay != null) {
            virtualDisplay.release();
            virtualDisplay = null;
        }
        
        Log.i(TAG, "MediaCodec recording stopped successfully");
    }
    
    public boolean isRecording() {
        return isRecording;
    }
    
    public String getStreamUrl() {
        return streamingServer != null ? "http://" + streamingServer.getLocalIpAddress() + ":" + streamingServer.getPort() : null;
    }
    
    private void encodingLoop() {
        Log.i(TAG, "Encoding loop started");
        
        MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
        
        while (!stopEncoding && isRecording) {
            try {
                // 获取编码后的数据
                int outIndex = mediaCodec.dequeueOutputBuffer(bufferInfo, TIMEOUT_USEC);
                
                if (outIndex >= 0) {
                    ByteBuffer outputBuffer = mediaCodec.getOutputBuffer(outIndex);
                    
                    if (outputBuffer != null && bufferInfo.size > 0) {
                        // 帧率控制
                        long currentTime = System.currentTimeMillis();
                        if (lastFrameTime > 0) {
                            long frameInterval = currentTime - lastFrameTime;
                            if (frameInterval < TARGET_FRAME_INTERVAL_MS) {
                                // 如果帧间隔太短，稍微等待
                                try {
                                    Thread.sleep(TARGET_FRAME_INTERVAL_MS - frameInterval);
                                } catch (InterruptedException e) {
                                    break;
                                }
                            }
                        }
                        lastFrameTime = currentTime;
                        
                        // 处理编码后的数据
                        processEncodedData(outputBuffer, bufferInfo);
                        frameCount++;
                        
                        // 控制日志输出频率
                        if (currentTime - lastLogTime >= LOG_INTERVAL_MS) {
                            double actualFps = frameCount * 1000.0 / (currentTime - (lastLogTime > 0 ? lastLogTime : currentTime));
                            Log.d(TAG, "Encoding active - frame count: " + frameCount + 
                                  ", buffer size: " + bufferInfo.size + " bytes, FPS: " + String.format("%.1f", actualFps));
                            lastLogTime = currentTime;
                        }
                    }
                    
                    mediaCodec.releaseOutputBuffer(outIndex, false);
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat newFormat = mediaCodec.getOutputFormat();
                    Log.i(TAG, "Output format changed: " + newFormat);
                } else if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    // 没有可用的输出缓冲区，立即重试
                    // 不sleep，直接继续循环
                }
                
            } catch (Exception e) {
                Log.e(TAG, "Error in encoding loop", e);
                break;
            }
        }
        
        Log.i(TAG, "Encoding loop ended");
    }
    
    private void processEncodedData(ByteBuffer outputBuffer, MediaCodec.BufferInfo bufferInfo) {
        if (streamingServer == null) {
            return;
        }
        
        try {
            // 读取H.264编码数据
            byte[] h264Data = new byte[bufferInfo.size];
            outputBuffer.position(bufferInfo.offset);
            outputBuffer.get(h264Data, 0, bufferInfo.size);
            
            // 直接使用H.264数据进行HLS推流
            if (hlsStreamer != null) {
                hlsStreamer.addH264Frame(h264Data, bufferInfo.presentationTimeUs, 
                    (bufferInfo.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0);
            }
            
            // 同时为MJPEG流创建JPEG帧（用于兼容性）
            byte[] jpegFrame = createHighQualityTestFrame();
            if (jpegFrame != null) {
                streamingServer.updateFrame(jpegFrame);
            }
            
        } catch (Exception e) {
            Log.e(TAG, "Error processing encoded data", e);
        }
    }
    
    private byte[] createHighQualityTestFrame() {
        try {
            // 使用原始屏幕分辨率
            android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                width, height, android.graphics.Bitmap.Config.ARGB_8888); // 使用高质量格式
            
            // 创建复杂的测试图像
            android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
            android.graphics.Paint paint = new android.graphics.Paint();
            
            // 创建渐变背景
            android.graphics.LinearGradient gradient = new android.graphics.LinearGradient(
                0, 0, width, height,
                new int[]{0xFF4CAF50, 0xFF2196F3, 0xFF9C27B0, 0xFFFF9800},
                new float[]{0.0f, 0.33f, 0.66f, 1.0f},
                android.graphics.Shader.TileMode.CLAMP);
            paint.setShader(gradient);
            canvas.drawRect(0, 0, width, height, paint);
            
            // 添加动态元素
            paint.setShader(null);
            paint.setColor(0xFFFFFFFF);
            paint.setTextSize(Math.min(width, height) / 20); // 根据屏幕大小调整字体
            paint.setAntiAlias(true);
            
            // 添加时间戳
            String timestamp = java.text.SimpleDateFormat.getTimeInstance().format(new java.util.Date());
            canvas.drawText("MediaCodec 60FPS Test", 50, 100, paint);
            canvas.drawText("Frame: " + frameCount, 50, 200, paint);
            canvas.drawText("Time: " + timestamp, 50, 300, paint);
            canvas.drawText("Resolution: " + width + "x" + height, 50, 400, paint);
            
            // 添加一些几何图形增加复杂度
            paint.setColor(0x80FFFFFF);
            for (int i = 0; i < 10; i++) {
                int x = (frameCount + i * 100) % width;
                int y = (frameCount + i * 50) % height;
                canvas.drawCircle(x, y, 20 + i * 5, paint);
            }
            
            // 转换为高质量JPEG
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, outputStream); // 高质量
            byte[] jpegData = outputStream.toByteArray();
            
            bitmap.recycle();
            outputStream.close();
            
            return jpegData;
            
        } catch (Exception e) {
            Log.e(TAG, "Error creating high quality test frame", e);
            return null;
        }
    }
    
    private byte[] createTestFrame() {
        // 保留原来的方法作为备用
        return createHighQualityTestFrame();
    }
}
