import 'package:flutter/services.dart';
import 'package:native_video_player/src/video_info.dart';
import 'package:native_video_player/src/video_source.dart';

class NativeVideoPlayerApi {
  final int viewId;
  final void Function() onPlaybackReady;
  final void Function() onRenderedFirstFrame;
  final void Function() onPlaybackEnded;
  final void Function(int) onPlaybackPositionChanged;
  final void Function(String?) onError;
  late final MethodChannel _channel;

  NativeVideoPlayerApi({
    required this.viewId,
    required this.onPlaybackReady,
    required this.onRenderedFirstFrame,
    required this.onPlaybackEnded,
    required this.onPlaybackPositionChanged,
    required this.onError,
  }) {
    final name = 'me.albemala.native_video_player.api.$viewId';
    _channel = MethodChannel(name);
    _channel.setMethodCallHandler(_handleMethodCall);
  }

  void dispose() {
    _channel.setMethodCallHandler(null);
  }

  Future<dynamic> _handleMethodCall(MethodCall call) async {
    switch (call.method) {
      case 'onPlaybackReady':
        onPlaybackReady();
        return;
      case 'onRenderedFirstFrame':
        onRenderedFirstFrame();
        return;
      case 'onPlaybackEnded':
        onPlaybackEnded();
        return;
      case 'onPlaybackPositionChanged':
        final position = call.arguments as int;
        onPlaybackPositionChanged(position);
        return;
      case 'onError':
        // final errorCode = call.arguments['errorCode'] as int;
        // final errorMessage = call.arguments['errorMessage'] as String;
        final message = call.arguments as String;
        onError(message);
        return;
    }
    throw UnsupportedError('Unrecognized method ${call.method}');
  }

  Future<void> loadVideoSource(VideoSource videoSource) async {
    await _channel.invokeMethod<void>(
      'loadVideoSource',
      videoSource.toJson(),
    );
  }

  Future<VideoInfo?> getVideoInfo() async {
    final response = await _channel.invokeMethod<Map<Object?, Object?>>(
      'getVideoInfo',
    );
    if (response == null) return null;
    return VideoInfo.fromJson(Map<String, dynamic>.from(response));
  }

  Future<void> play() async {
    await _channel.invokeMethod<void>(
      'play',
    );
  }

  Future<void> pause() async {
    await _channel.invokeMethod<void>(
      'pause',
    );
  }

  Future<void> stop() async {
    await _channel.invokeMethod<void>(
      'stop',
    );
  }

  Future<bool?> isPlaying() async {
    return _channel.invokeMethod<bool?>(
      'isPlaying',
    );
  }

  Future<void> seekTo(int position) async {
    await _channel.invokeMethod<void>('seekTo', position);
  }

  Future<void> seekToAndWaitForFrame(int position) async {
    await _channel.invokeMethod<void>('seekToAndWaitForFrame', position);
  }

  Future<int?> getPlaybackPosition() async {
    return _channel.invokeMethod<int?>(
      'getPlaybackPosition',
    );
  }

  Future<void> setVolume(double volume) async {
    await _channel.invokeMethod<bool>(
      'setVolume',
      volume,
    );
  }

  Future<void> setVideoOutputVisible(bool visible) async {
    await _channel.invokeMethod<void>('setVideoOutputVisible', visible);
  }

  Future<void> setPlaybackSpeed(double speed) async {
    await _channel.invokeMethod<bool>(
      'setPlaybackSpeed',
      speed,
    );
  }

  // ignore: avoid_positional_boolean_parameters
  Future<void> setLoop(bool loop) async {
    await _channel.invokeMethod<bool>(
      'setLoop',
      loop,
    );
  }
}
