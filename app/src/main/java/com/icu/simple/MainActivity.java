package com.icu.simple;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.widget.TextView;
import android.content.Intent;
import android.net.Uri;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.UnderlineSpan;
import android.util.Log;

public class MainActivity extends AppCompatActivity {
    private static final String TAG = "MainActivity";

    private static final int SCREEN_SHOT = 0;
    private static final int SCREEN_RECORDER = 1;
    private static final int LIVE_STREAM = 2;
    private static final int STORAGE_REQUEST_CODE = 102;
    private static final int AUDIO_REQUEST_CODE   = 103;

    MediaProjection mediaProjection;
    MediaProjectionManager projectionManager;
    AudioManager audioManager;
    TextView streamInfoText;

    Capture capture = new Capture();
    Recorder recorder = new Recorder();
    LiveRecorder liveRecorder;
    MediaCodecRecorder mediaCodecRecorder;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        
        Log.i(TAG, "MainActivity onCreate - Initializing screen recorder app");

        // 检查并请求录音权限
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            Log.d(TAG, "Requesting RECORD_AUDIO permission");
            ActivityCompat.requestPermissions(this,
                    new String[] {Manifest.permission.RECORD_AUDIO}, AUDIO_REQUEST_CODE);
        } else {
            Log.d(TAG, "RECORD_AUDIO permission already granted");
        }
        
        // 对于Android 13+，WRITE_EXTERNAL_STORAGE权限不再需要请求
        // 但为了兼容性，我们仍然检查READ_EXTERNAL_STORAGE权限
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                Log.d(TAG, "Requesting WRITE_EXTERNAL_STORAGE permission");
                ActivityCompat.requestPermissions(this,
                        new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE}, STORAGE_REQUEST_CODE);
            } else {
                Log.d(TAG, "WRITE_EXTERNAL_STORAGE permission already granted");
            }
        } else {
            Log.d(TAG, "Android 13+, WRITE_EXTERNAL_STORAGE permission not required");
        }

        projectionManager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        audioManager = ((AudioManager) getSystemService(AUDIO_SERVICE));
        capture.initParams(MainActivity.this);
        recorder.initParams(this);
        
        Log.d(TAG, "Core services initialized - MediaProjectionManager, AudioManager, Capture, Recorder");
        
        // 初始化LiveRecorder（在Activity完全初始化后）
        liveRecorder = new LiveRecorder(this);
        Log.d(TAG, "LiveRecorder initialized");
        
        // 初始化UI组件
        streamInfoText = findViewById(R.id.stream_info);
        Log.d(TAG, "UI components initialized");
        
        Log.i(TAG, "MainActivity initialization completed successfully");
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);

        Log.d(TAG, "Permission request result - Request code: " + requestCode + 
              ", Permissions: " + java.util.Arrays.toString(permissions) + 
              ", Results: " + java.util.Arrays.toString(grantResults));

        if (requestCode == STORAGE_REQUEST_CODE || requestCode == AUDIO_REQUEST_CODE) {
            // 检查grantResults数组是否为空或长度为0
            if (grantResults.length == 0 || grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                Log.e(TAG, "Required permission denied, finishing activity");
                finish();
            } else {
                Log.i(TAG, "Required permission granted successfully");
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        
        Log.d(TAG, "onActivityResult - Request code: " + requestCode + 
              ", Result code: " + resultCode + ", Data: " + (data != null ? "present" : "null"));
        
        // 启动前台服务以支持MediaProjection
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Log.d(TAG, "Android 14+, starting MediaProjectionService");
            Intent serviceIntent = new Intent(this, MediaProjectionService.class);
            startForegroundService(serviceIntent);
            
            // 等待服务启动完成
            new Handler().postDelayed(new Runnable() {
                @Override
                public void run() {
                    Log.d(TAG, "MediaProjectionService started, handling MediaProjection");
                    handleMediaProjection(requestCode, resultCode, data);
                }
            }, 500);
        } else {
            // Android 13及以下直接处理
            Log.d(TAG, "Android 13-, handling MediaProjection directly");
            handleMediaProjection(requestCode, resultCode, data);
        }
    }
    
    private void handleMediaProjection(int requestCode, int resultCode, Intent data) {
        Log.d(TAG, "handleMediaProjection - Request code: " + requestCode + ", Result code: " + resultCode);
        
        if (requestCode == SCREEN_SHOT) {
            Log.i(TAG, "Handling screen shot request");
            mediaProjection = projectionManager.getMediaProjection(resultCode, data);
            capture.initCapture(mediaProjection);
            new Handler().postDelayed(new Runnable() {
                @Override
                public void run() {
                    Log.d(TAG, "Executing screen capture");
                    capture.capture();
                    // 截屏完成后清理MediaProjection实例
                    if (mediaProjection != null) {
                        mediaProjection.stop();
                        mediaProjection = null;
                        Log.d(TAG, "MediaProjection cleaned up after screen capture");
                    }
                }
            }, 300);
        } else if (requestCode == SCREEN_RECORDER) {
            Log.i(TAG, "Handling screen recorder request");
            mediaProjection = projectionManager.getMediaProjection(resultCode, data);
            recorder.initRecorder(mediaProjection);
            recorder.startRecord();
            Log.i(TAG, "Screen recording started");
        } else if (requestCode == LIVE_STREAM) {
            Log.i(TAG, "Handling live stream request");
            Log.d(TAG, "Result code: " + resultCode + ", Data: " + (data != null ? "present" : "null"));
            
            mediaProjection = projectionManager.getMediaProjection(resultCode, data);
            Log.d(TAG, "MediaProjection obtained: " + (mediaProjection != null ? "success" : "failed"));
            
            if (mediaProjection == null) {
                Log.e(TAG, "Failed to get MediaProjection, resultCode: " + resultCode);
                Utils.print(this, "获取录屏权限失败");
                return;
            }
            
            // 使用新的MediaCodecRecorder
            mediaCodecRecorder = new MediaCodecRecorder(this);
            mediaCodecRecorder.initRecorder(mediaProjection);
            
            if (mediaCodecRecorder.startRecording()) {
                String streamUrl = mediaCodecRecorder.getStreamUrl();
                Log.i(TAG, "MediaCodec streaming started successfully");
                Log.i(TAG, "Stream URL: " + streamUrl);
                Utils.print(this, "直播已开始 (MediaCodec方案)");
                updateStreamInfo(streamUrl, streamUrl + "/stream");
            } else {
                Log.e(TAG, "Failed to start floating surface streaming");
                Utils.print(this, "直播启动失败");
                streamInfoText.setText("直播启动失败");
            }
        }
    }

    public void StartScreenShot(View view) {
        Log.i(TAG, "User clicked StartScreenShot button");
        // 每次截屏都重新获取MediaProjection权限
        startActivityForResult(projectionManager.createScreenCaptureIntent(), SCREEN_SHOT);
    }

    public void StartRecorder(View view) {
        Log.i(TAG, "User clicked StartRecorder button");
        // 每次录屏都重新获取MediaProjection权限
        startActivityForResult(projectionManager.createScreenCaptureIntent(), SCREEN_RECORDER);
    }

    public void StopRecorder(View view) {
        Log.i(TAG, "User clicked StopRecorder button");
        if (recorder.isRunning()) {
            String savePath = recorder.stopRecord();
            Log.i(TAG, "Screen recording stopped, saved to: " + savePath);
            Utils.scanFile(this, savePath);
            // 停止录制后清理MediaProjection实例
            if (mediaProjection != null) {
                mediaProjection.stop();
                mediaProjection = null;
                Log.d(TAG, "MediaProjection cleaned up after recording stop");
            }
        } else {
            Log.w(TAG, "StopRecorder called but recorder is not running");
        }
    }

    public void StartLiveStream(View view) {
        Log.i(TAG, "User clicked StartLiveStream button");
        // 启动实时直播 - 使用新的SimpleSurfaceRecorder
        startActivityForResult(projectionManager.createScreenCaptureIntent(), LIVE_STREAM);
    }

    public void StopLiveStream(View view) {
        Log.i(TAG, "User clicked StopLiveStream button");
        if (mediaCodecRecorder != null && mediaCodecRecorder.isRecording()) {
            mediaCodecRecorder.stopRecording();
            Log.i(TAG, "MediaCodec streaming stopped by user");
            Utils.print(this, "直播已停止");
            streamInfoText.setText("直播已停止");
            streamInfoText.setMovementMethod(null); // 清除链接点击功能
            // 停止直播后清理MediaProjection实例
            if (mediaProjection != null) {
                mediaProjection.stop();
                mediaProjection = null;
                Log.d(TAG, "MediaProjection cleaned up after live stream stop");
            }
        } else {
            Log.w(TAG, "StopLiveStream called but live streaming is not active");
        }
    }
    
    private void updateStreamInfo(String streamUrl, String mjpegUrl) {
        String testUrl = streamUrl + "/test";
        String exoPlayerUrl = streamUrl + "/exoplayer";
        String info = "📱 直播已开始\n\n" +
                "🌐 网页观看: " + streamUrl + "\n" +
                "🔧 测试页面: " + testUrl + "\n" +
                "🎬 ExoPlayer测试: " + exoPlayerUrl + "\n" +
                "📺 流地址: " + mjpegUrl + "\n\n" +
                "💡 使用说明:\n" +
                "• 在浏览器中打开网页地址\n" +
                "• 或在VLC中打开流地址\n" +
                "• 确保设备在同一网络下";
        
        // 创建可点击的文本
        SpannableString spannableString = new SpannableString(info);
        
        // 找到网址位置并设置为可点击
        int webUrlStart = info.indexOf(streamUrl);
        if (webUrlStart != -1) {
            int webUrlEnd = webUrlStart + streamUrl.length();
            spannableString.setSpan(new ClickableSpan() {
                @Override
                public void onClick(View widget) {
                    openUrlInBrowser(streamUrl);
                }
            }, webUrlStart, webUrlEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            spannableString.setSpan(new UnderlineSpan(), webUrlStart, webUrlEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        
        // 找到测试页面地址位置并设置为可点击
        int testUrlStart = info.indexOf(testUrl);
        if (testUrlStart != -1) {
            int testUrlEnd = testUrlStart + testUrl.length();
            spannableString.setSpan(new ClickableSpan() {
                @Override
                public void onClick(View widget) {
                    openUrlInBrowser(testUrl);
                }
            }, testUrlStart, testUrlEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            spannableString.setSpan(new UnderlineSpan(), testUrlStart, testUrlEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        
        // 找到ExoPlayer测试页面地址位置并设置为可点击
        int exoPlayerUrlStart = info.indexOf(exoPlayerUrl);
        if (exoPlayerUrlStart != -1) {
            int exoPlayerUrlEnd = exoPlayerUrlStart + exoPlayerUrl.length();
            spannableString.setSpan(new ClickableSpan() {
                @Override
                public void onClick(View widget) {
                    openUrlInBrowser(exoPlayerUrl);
                }
            }, exoPlayerUrlStart, exoPlayerUrlEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            spannableString.setSpan(new UnderlineSpan(), exoPlayerUrlStart, exoPlayerUrlEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        
        // 找到MJPEG流地址位置并设置为可点击
        int mjpegUrlStart = info.indexOf(mjpegUrl);
        if (mjpegUrlStart != -1) {
            int mjpegUrlEnd = mjpegUrlStart + mjpegUrl.length();
            spannableString.setSpan(new ClickableSpan() {
                @Override
                public void onClick(View widget) {
                    openUrlInBrowser(mjpegUrl);
                }
            }, mjpegUrlStart, mjpegUrlEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            spannableString.setSpan(new UnderlineSpan(), mjpegUrlStart, mjpegUrlEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        
        streamInfoText.setText(spannableString);
        streamInfoText.setMovementMethod(LinkMovementMethod.getInstance());
    }
    
    private void openUrlInBrowser(String url) {
        try {
            Log.d(TAG, "Opening URL in browser: " + url);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setData(Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            Utils.print(this, "正在打开浏览器: " + url);
            Log.i(TAG, "Browser opened successfully for URL: " + url);
        } catch (Exception e) {
            Log.e(TAG, "Failed to open browser for URL: " + url, e);
            Utils.print(this, "无法打开浏览器: " + e.getMessage());
        }
    }

    public void Mute(View view) {
        Log.i(TAG, "User clicked Mute button");
        audioManager.setMicrophoneMute(true);
        Log.d(TAG, "Microphone muted: " + audioManager.isMicrophoneMute());
        Utils.print(MainActivity.this, "点击静音按钮" + audioManager.isMicrophoneMute());
    }

    public void UnMute(View view) {
        Log.i(TAG, "User clicked UnMute button");
        audioManager.setMicrophoneMute(false);
        Log.d(TAG, "Microphone unmuted: " + audioManager.isMicrophoneMute());
        Utils.print(MainActivity.this, "点击取消静音按钮" + audioManager.isMicrophoneMute());
    }
}