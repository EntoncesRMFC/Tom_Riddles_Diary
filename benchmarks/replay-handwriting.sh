input keyevent KEYCODE_WAKEUP
wm dismiss-keyguard
input swipe 150 550 800 700 180
sleep 2
dumpsys gfxinfo com.notebook.parchmentai reset >/dev/null
i=0
while [ "$i" -lt 32 ]; do
    y=$((420 + i * 21))
    input swipe 150 "$y" 850 "$((y + 120))" 160
    i=$((i + 1))
done
sleep 2
dumpsys gfxinfo com.notebook.parchmentai
