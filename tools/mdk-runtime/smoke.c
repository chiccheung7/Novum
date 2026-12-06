/* SPDX-License-Identifier: Apache-2.0
 * Standalone Android-shell smoke test; does not create an app or change settings.
 */
#include <stdio.h>
#include <string.h>
#include "libavcodec/avcodec.h"
#include "libavformat/avformat.h"
#include "libavutil/avutil.h"
#include "libavutil/frame.h"

static int decode_one(const char *path, enum AVMediaType type, int seek) {
    AVFormatContext *format = NULL;
    AVCodecContext *context = NULL;
    AVFrame *frame = NULL;
    AVPacket *packet = NULL;
    const AVCodec *codec = NULL;
    int result = 1, decoded = 0;
    if (avformat_open_input(&format, path, NULL, NULL) < 0 ||
        avformat_find_stream_info(format, NULL) < 0) goto end;
    int stream = av_find_best_stream(format, type, -1, -1, &codec, 0);
    if (stream < 0 || !codec) goto end;
    context = avcodec_alloc_context3(codec);
    if (!context || avcodec_parameters_to_context(context, format->streams[stream]->codecpar) < 0 ||
        avcodec_open2(context, codec, NULL) < 0) goto end;
    frame = av_frame_alloc();
    packet = av_packet_alloc();
    if (!frame || !packet) goto end;
    while (av_read_frame(format, packet) >= 0) {
        if (packet->stream_index == stream && avcodec_send_packet(context, packet) >= 0) {
            if (avcodec_receive_frame(context, frame) >= 0) decoded++;
        }
        av_packet_unref(packet);
        if (decoded) break;
    }
    if (!decoded && avcodec_send_packet(context, NULL) >= 0 && avcodec_receive_frame(context, frame) >= 0) decoded++;
    if (!decoded || (type == AVMEDIA_TYPE_VIDEO && (frame->width <= 0 || frame->height <= 0)) ||
        (type == AVMEDIA_TYPE_AUDIO && frame->nb_samples <= 0)) goto end;
    if (seek && av_seek_frame(format, stream, 0, AVSEEK_FLAG_BACKWARD) < 0) goto end;
    printf("{\"fixture\":\"%s\",\"decoder\":\"%s\",\"width\":%d,\"height\":%d,\"samples\":%d,\"seek\":%s,\"passed\":true}\n",
        type == AVMEDIA_TYPE_VIDEO ? "video" : "audio", codec->name, frame->width, frame->height,
        frame->nb_samples, seek ? "true" : "false");
    result = 0;
end:
    av_packet_free(&packet);
    av_frame_free(&frame);
    avcodec_free_context(&context);
    avformat_close_input(&format);
    return result;
}

int main(int argc, char **argv) {
    if (argc < 3) return 2;
    const char *config = avcodec_configuration();
    if (!strstr(avcodec_license(), "LGPL version 2.1 or later") ||
        strstr(config, "--enable-gpl") || strstr(config, "--enable-nonfree") || strstr(config, "--enable-wolfssl")) return 3;
    void *opaque = NULL;
    const char *protocol;
    int http = 0, tcp = 0, crypto = 0, file = 0;
    while ((protocol = avio_enum_protocols(&opaque, 0))) {
        if (!strcmp(protocol, "https") || !strcmp(protocol, "tls")) return 4;
        http |= !strcmp(protocol, "http");
        tcp |= !strcmp(protocol, "tcp");
        crypto |= !strcmp(protocol, "crypto");
        file |= !strcmp(protocol, "file");
    }
    if (!http || !tcp || !crypto || !file) return 5;
    printf("{\"avutil\":%u,\"avcodec\":%u,\"avformat\":%u,\"http_tcp_crypto_file\":true,\"external_tls\":false,\"license\":\"LGPL-2.1-or-later\"}\n",
        avutil_version(), avcodec_version(), avformat_version());
    if (decode_one(argv[1], AVMEDIA_TYPE_VIDEO, 0) || decode_one(argv[2], AVMEDIA_TYPE_AUDIO, 1)) return 6;
    if (argc > 3 && decode_one(argv[3], AVMEDIA_TYPE_VIDEO, 0)) return 7;
    return 0;
}
