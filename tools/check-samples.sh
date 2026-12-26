#!/bin/sh
# Decodes the files that the unit tests wrote with ffmpeg, and compares each FLAC file with its WAV twin
# and the repaired video with the whole one.
# Usage: sh tools/check-samples.sh <folder with samples>
cd "$1" || exit 1
good=0
for flac in *-*.flac; do
  case "$flac" in *damaged*) continue ;; esac # broken on purpose
  wav="${flac%.flac}.wav"
  a=$(ffmpeg -v error -xerror -i "$flac" -f s32le -acodec pcm_s32le - 2>err.txt | md5sum)
  b=$(ffmpeg -v error -xerror -i "$wav" -f s32le -acodec pcm_s32le - 2>>err.txt | md5sum)
  if [ "$a" = "$b" ] && [ ! -s err.txt ]; then good=$((good + 1)); else echo "DIFFERENT: $flac $(head -2 err.txt)"; fi
done
echo "$good of $(ls *-*.flac | grep -vc damaged) FLAC files are identical to their WAV files"
for file in cut.wav cut.flac; do
  echo "$file: $(ffmpeg -v error -i "$file" -f s16le - 2>/dev/null | wc -c) bytes of sound, length $(ffprobe -v error -show_entries format=duration -of csv=p=0 "$file")"
done
for file in video.mp4 video-whole.mp4 video-repaired.mp4; do
  ffmpeg -v error -xerror -i "$file" -enc_time_base:v demux -fps_mode passthrough -f null - 2>err.txt && [ ! -s err.txt ] && echo "$file: fine" || echo "BROKEN: $file $(head -2 err.txt)"
done
cmp video-whole.mp4 video-repaired.mp4 && echo "the repaired video is identical to the whole one"
rm -f err.txt
