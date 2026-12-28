// Tchat du 16/9 dans le jeu installé (EMU129-311). Le même que sur le site (chat.js), dans une vue web posée à côté du jeu
// par Ruffle (ruffle/web-chat.patch). Le jeu n'est pas dans cette page : c'est Ruffle qui place les deux, passe la main de
// l'un à l'autre et transmet les demandes du jeu par les fonctions host… de window.
import { ChatPanel } from "./chat.js";

const isMac = /Mac/.test(navigator.platform);
const tell = (name, value = "") => window.ipc.postMessage(`${name} ${value}`);

// Le clavier passe du jeu à la vue en plusieurs étapes : ce que le joueur tape entre-temps est encore pour la saisie
const FOCUS_DELAY = 1000;

class WindowChatPanel extends ChatPanel {
  space = { width: 0, height: 0 };
  focusTime = -Infinity;

  get isTakingFocus() {
    return !document.hasFocus() && performance.now() < this.focusTime + FOCUS_DELAY;
  }

  getSpace() {
    // Appelée avant l'initialisation de `space` par le constructeur de ChatPanel
    return this.space ?? { width: 0, height: 0 };
  }

  place(layout) {
    tell("layout", layout ? `${layout.panel} ${this.state.isOnRight ? 1 : 0}` : "0 0");
  }

  focusInput() {
    if (!this.isShown) return;
    if (!document.hasFocus()) {
      this.focusTime = performance.now();
      tell("takeFocus");
    }
    super.focusInput();
  }

  focusGame() {
    this.focusTime = -Infinity;
    this.input.blur();
    tell("focusGame");
  }

  moveGameMouse(clientY) {
    tell("mouse", clientY);
  }
}

const panel = document.getElementById("chat");
// Ruffle fait oublier au jeu les touches tenues quand la vue prend la main
const chat = new WindowChatPanel(panel, document.createElement("div"), () => {});

window.hostResize = (width, height) => {
  chat.space = { width, height };
  chat.arrange();
};
window.hostSend = (body) => {
  chat.receive("", { body });
};
window.hostReceive = async (number) => {
  const answer = await chat.wait();
  tell("gesture", `${number} ${await answer.text()}`);
};
// Tapé pendant que le jeu a la main : le début d'un message, peut-être (voir Typing dans chat.js), ou sa suite
window.hostTyped = (text) => {
  for (const character of text) {
    chat.typing.add(character, chat.isTakingFocus);
    if (chat.isTakingFocus) chat.input.value += character;
  }
};
window.hostPaste = (text) => {
  const field = document.activeElement;
  if (field instanceof HTMLInputElement) document.execCommand("insertText", false, text);
};

// Maj + clic sur un objet du jeu : la touche est enfoncée ici, le jeu et Ruffle ne la voient pas
let held = "";
addEventListener("focus", () => {
  held = "";
  tell("focused");
});
for (const name of ["keydown", "keyup", "mousedown"]) {
  addEventListener(name, (event) => {
    const keys = `${event.shiftKey ? "shift" : ""} ${event.ctrlKey ? "control" : ""}`.trim();
    if (keys === held) return;
    held = keys;
    tell("held", keys);
  }, true);
}

const isField = (element) => element === chat.input || element === chat.search;

addEventListener("keydown", (event) => {
  const isCommand = isMac ? event.metaKey : event.ctrlKey;
  // Hors des champs, les touches sont pour le jeu : seule la copie d'un message sélectionné reste ici
  if (!isField(event.target) && performance.now() < chat.focusTime + FOCUS_DELAY) {
    chat.input.focus();
  } else if (!isField(event.target)) {
    const isModifier = /^(Shift|Control|Alt|AltGraph|Meta)$/.test(event.key);
    if (!isModifier && !isCommand) chat.focusGame();
  }
  if (!isMac || !isCommand) return;
  // Sur Mac, ces raccourcis viennent du menu « Édition », que le jeu n'a pas
  const command = { a: "selectAll", c: "copy", x: "cut", z: event.shiftKey ? "redo" : "undo" }[event.key.toLowerCase()];
  if (command) document.execCommand(command);
  else if (event.key.toLowerCase() === "v") tell("paste");
  else return;
  event.preventDefault();
}, true);

// Le menu de la vue ne sert qu'à copier et coller : ailleurs, il proposerait de recharger la page
addEventListener("contextmenu", (event) => {
  if (!isField(event.target) && !getSelection().toString()) event.preventDefault();
});

tell("ready");
