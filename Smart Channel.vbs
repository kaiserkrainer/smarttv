' Opens the Smart Channel tablet app. Everything now runs on the TV box; this computer is only a remote.
' Put your TV box's address here (shown in your router, or in the phone app once it has found the box).
box = "YOUR-BOX-IP"
Set sh = CreateObject("WScript.Shell")
sh.Run "msedge --app=http://" & box & ":8765/ --window-size=1280,820", 1, False
