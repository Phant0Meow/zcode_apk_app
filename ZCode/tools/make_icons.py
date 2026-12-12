# 重新生成 ZCode 的旧版桌面图标（PNG）。需要 Pillow：python make_icons.py
#
# 桌面图标有两套：
#   - Android 8+：自适应图标，见 res/mipmap-anydpi-v26/ 和 res/drawable/ic_launcher_background.xml、ic_zcode_logo.xml（不用这个脚本）
#   - Android 7.x 和个别读取 PNG 的场合：这里由官方图标（icon-1024.png，黑色圆角方块 + 白色 logo）缩小出来的 PNG
import os

from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "app", "src", "main", "res")
SIZES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}


def main():
    icon = Image.open(os.path.join(HERE, "icon-1024.png")).convert("RGBA")
    side, _ = icon.size
    # 圆形版：把方形图裁成圆（透明的外面裁掉，黑色圆角方块裁成黑圆，logo 居中不变）
    mask = Image.new("L", (side * 4, side * 4), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, side * 4 - 1, side * 4 - 1), fill=255)
    mask = mask.resize((side, side), Image.LANCZOS)
    round_icon = icon.copy()
    round_icon.putalpha(Image.composite(icon.getchannel("A"), Image.new("L", icon.size, 0), mask))
    for density, px in SIZES.items():
        folder = os.path.join(RES, "mipmap-" + density)
        os.makedirs(folder, exist_ok=True)
        icon.resize((px, px), Image.LANCZOS).save(os.path.join(folder, "ic_launcher.png"))
        round_icon.resize((px, px), Image.LANCZOS).save(os.path.join(folder, "ic_launcher_round.png"))
        print(density, px)


if __name__ == "__main__":
    main()
