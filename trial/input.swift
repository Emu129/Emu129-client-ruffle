// Commands on the standard input, one per line; positions are those of the window of the game.
import CoreGraphics
import Foundation

setbuf(stdout, nil)
let pid = Int32(CommandLine.arguments[1])!
let titleHeight = 28.0

func window() -> CGRect? {
  let list = CGWindowListCopyWindowInfo([.optionOnScreenOnly], kCGNullWindowID) as? [[String: Any]] ?? []
  for item in list where item[kCGWindowOwnerPID as String] as? Int32 == pid {
    if let bounds = item[kCGWindowBounds as String] as? NSDictionary, let rect = CGRect(dictionaryRepresentation: bounds), rect.width > 300 {
      return rect
    }
  }
  return nil
}

let source = CGEventSource(stateID: .hidSystemState)
var place = CGPoint.zero
var held: CGEventFlags = []

func mouse(_ type: CGEventType) {
  let event = CGEvent(mouseEventSource: source, mouseType: type, mouseCursorPosition: place, mouseButton: .left)!
  event.flags = held
  event.post(tap: .cghidEventTap)
}

while let line = readLine() {
  let words = line.split(separator: " ").map(String.init)
  switch words[0] {
  case "window":
    while window() == nil { usleep(300_000) }
    print("WINDOW \(window()!)")
  case "move":
    let origin = window()?.origin ?? .zero
    place = CGPoint(x: origin.x + Double(words[1])!, y: origin.y + titleHeight + Double(words[2])!)
    mouse(.mouseMoved)
  case "down": mouse(.leftMouseDown)
  case "up": mouse(.leftMouseUp)
  case "key":
    let code = CGKeyCode(words[1])!
    let isDown = words[2] == "down"
    let flag: CGEventFlags? = code == 56 ? .maskShift : code == 55 ? .maskCommand : nil
    if let flag { if isDown { held.insert(flag) } else { held.remove(flag) } }
    let event = CGEvent(keyboardEventSource: source, virtualKey: code, keyDown: isDown)!
    event.flags = held
    event.post(tap: .cghidEventTap)
  default: break
  }
  print("DONE")
}
