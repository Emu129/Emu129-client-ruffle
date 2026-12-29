// Tchat de l'affichage « Moderne (16/9) » (EMU129-306) : la page le dessine à côté du jeu, comme l'application du Retro.
// Le jeu garde toute la logique (canaux, commandes, raccourcis, menus) : il envoie les messages, la page renvoie les gestes.
//
// Le jeu et la page se parlent par deux adresses que la page intercepte, sans réseau, comme « window-activity » :
//  - chat-panel/send : ce que le jeu envoie, une liste d'événements ;
//  - chat-panel/receive : le jeu y demande le prochain geste du joueur, et la page répond quand il y en a un.
// Pas d'ExternalInterface : voir index.html.

export const STAGE = { width: 742, height: 556 };
// En pixels de la page, comme dans le Retro
const MIN_PANEL_WIDTH = 330;
const MIN_GAME_WIDTH = STAGE.width;
const LARGE_PANEL_WIDTH = 700;

const INFORMATION = 0;
const COMMANDS = 12;
const MAX_MESSAGES = 500;
const TYPING_DELAY = 3000;
const BOTTOM_MARGIN = 24;
const SPLIT_KEY = "emu129-chat-split";

const BACKGROUND = "14120D";
const MINIMUM_CONTRAST = 4.5;
const FILTER_COLORS = {
  0: "#009900", 2: "#000000", 3: "#0066FF", 4: "#663399", 5: "#FF9900", 6: "#737373", 7: "#663300", 8: "#0000CC", 9: "#FF00FF", 10: "#A3005A", 11: "#1E3ADB",
};

const ICONS = {
  search: '<circle cx="9" cy="9" r="5.5" fill="none" stroke="#494C4E" stroke-width="2.5"/><path d="M13 13l6 6" stroke="#494C4E" stroke-width="3" stroke-linecap="round"/>',
  clear: '<path d="M3 5.5h15M8 5V3h5v2" fill="none" stroke="#C0392B" stroke-width="2"/><path d="M4.5 7.5h12l-1 11.5h-10zM8.5 10v6.5M12.5 10v6.5" fill="none" stroke="#C0392B" stroke-width="1.8"/>',
  side: '<path d="M2 7.5h9V3l8 7.5-8 7.5v-4.5H2z" fill="#3A78B8" stroke="#24507D"/>',
};

const channels = (color) => [0, 2, 4].map((i) => parseInt(color.slice(i, i + 2), 16));
const luminance = (rgb) => rgb
  .map((value) => value / 255)
  .map((value) => value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4)
  .reduce((sum, value, i) => sum + value * [0.2126, 0.7152, 0.0722][i], 0);

/** La couleur à écrire sur le fond noir, éclaircie jusqu'à être lisible. Le jeu a déjà choisi celles des canaux. */
export function readableColor(color) {
  const name = color.slice(1);
  const back = luminance(channels(BACKGROUND));
  let rgb = channels(name);
  while ((luminance(rgb) + 0.05) / (back + 0.05) < MINIMUM_CONTRAST) rgb = rgb.map((value) => Math.ceil(value + (255 - value) * 0.1));
  return "#" + rgb.map((value) => value.toString(16).padStart(2, "0")).join("").toUpperCase();
}

const COLOR = /^#?([0-9A-F]{6})$/i;

/** Une couleur par thème : chat.css prend celle du thème choisi. */
export function setColors(element, color, darkColor) {
  const [, light] = COLOR.exec(color ?? "") ?? [];
  if (!light) return;
  const [, dark = light] = COLOR.exec(darkColor ?? "") ?? [];
  element.classList.add("chat-color");
  element.style.setProperty("--light", "#" + light);
  element.style.setProperty("--dark", readableColor("#" + dark));
}

/** Largeurs du panneau et du jeu dans la fenêtre, ou rien s'il n'y a pas la place pour les deux. */
export function computeLayout(width, height, isLimited) {
  let game = Math.min(width, height * STAGE.width / STAGE.height);
  let panel = width - game;
  if (panel > LARGE_PANEL_WIDTH && isLimited) panel /= 2;
  if (panel < MIN_PANEL_WIDTH) {
    panel = MIN_PANEL_WIDTH;
    game = width - panel;
  }
  return game < MIN_GAME_WIDTH ? undefined : { panel: Math.round(panel), game: Math.round(width - Math.round(panel)) };
}

/** Lit la liste d'événements d'une demande du jeu : count=2&action0=…&text0=…&action1=… */
export function readEvents(body) {
  const fields = new URLSearchParams(body);
  const events = Array.from({ length: Number(fields.get("count")) || 0 }, () => ({}));
  for (const [name, value] of fields) {
    const [, key, index] = /^([a-zA-Z]+)(\d+)$/.exec(name) ?? [];
    if (key && events[index]) events[index][key] = value;
  }
  return events;
}

/** Une touche tapée dans la saisie que le jeu doit connaître : envoi, historique, complétion, raccourcis avec Ctrl. */
export function isGameKey({ key, ctrlKey, metaKey, altKey }) {
  if (/^(Enter|ArrowUp|ArrowDown|Tab|F[1-46-9]|F10)$/.test(key)) return true;
  // AltGr est vu comme Ctrl + Alt sous Windows : il écrit un caractère. Cmd, sur Mac, est au navigateur.
  if (altKey || metaKey || !ctrlKey) return false;
  // Les autres appartiennent au champ de saisie ou au navigateur
  return key.length === 1 && !/[acvxzyrtwnl+=0]/i.test(key);
}

const simplify = (text) => text.normalize("NFD").replace(/\p{M}/gu, "").toLowerCase();

/** Recopie le HTML d'un message avec les seules balises du jeu : jamais d'autre élément, d'adresse ni de script. */
export function copyMessage(source, target, document) {
  for (const node of source.childNodes) {
    if (node.nodeType === 3) {
      target.append(node.data);
      continue;
    }
    if (node.nodeType !== 1) continue;
    let element = target;
    const tag = node.localName;
    if (tag === "br") {
      target.append(document.createElement("br"));
    } else if (tag === "b" || tag === "i" || tag === "u") {
      element = document.createElement(tag);
    } else if (tag === "font") {
      element = document.createElement("span");
      setColors(element, node.getAttribute("color"));
    } else if (tag === "a") {
      const [, parameters] = /^asfunction:onHref,(.+)$/s.exec(node.getAttribute("href") ?? "") ?? [];
      if (parameters) {
        element = document.createElement("a");
        element.dataset.parameters = parameters;
      }
    }
    copyMessage(node, element, document);
    if (element !== target) target.append(element);
  }
}

/**
 * Ce que le joueur tape pendant que le jeu a la main. Le jeu dit après coup quelle touche commence un message (les autres sont
 * des raccourcis) : le début de la phrase est alors déjà tapé, et la suite arrive encore de lui, en double.
 */
export class Typing {
  constructor(now = () => performance.now()) {
    this.now = now;
    this.keys = [];
  }

  /** isTaken : déjà dans la saisie. */
  add(character, isTaken = false) {
    this.keys = this.keys.filter(({ time }) => time > this.now() - TYPING_DELAY);
    this.keys.push({ character, time: this.now(), isTaken });
  }

  /** Le texte à écrire quand le jeu envoie ce caractère, vide s'il a déjà été écrit. */
  take(character) {
    const i = this.keys.findIndex((key) => key.character === character);
    if (i < 0) return character;
    this.keys.splice(0, i);
    if (this.keys[0].isTaken) {
      this.keys.shift();
      return "";
    }
    const text = this.keys.map((key) => key.character).join("");
    this.keys.shift();
    for (const key of this.keys) key.isTaken = true;
    return text;
  }
}

const TEMPLATE = `
  <div class="chat-header">
    <div class="chat-filters"></div>
    <button type="button" data-button="search" title="Rechercher dans le tchat"></button>
    <button type="button" data-button="clear" title="Effacer le tchat"></button>
    <button type="button" data-button="side" title="Changer le tchat de côté"></button>
  </div>
  <input class="chat-search" type="search" placeholder="Rechercher…" hidden>
  <div class="chat-messages chat-information"></div>
  <div class="chat-divider" title="Glisser pour agrandir"></div>
  <div class="chat-messages chat-conversation"></div>
  <div class="chat-entry">
    <button type="button" data-button="prefix">/s</button>
    <input type="text" autocomplete="off" spellcheck="false" aria-label="Message">
  </div>`;

export class ChatPanel {
  /** `releaseKeys` : fait oublier au jeu les touches tenues, avant que la saisie prenne la main. */
  constructor(panel, game, releaseKeys) {
    Object.assign(this, { panel, game, releaseKeys });
    this.gestures = [];
    this.state = { wanted: false, visible: new Set() };
    this.parser = new DOMParser();
    this.typing = new Typing();
    panel.innerHTML = TEMPLATE;
    const find = (selector) => panel.querySelector(selector);
    this.filters = find(".chat-filters");
    this.search = find(".chat-search");
    this.information = find(".chat-information");
    this.conversation = find(".chat-conversation");
    this.divider = find(".chat-divider");
    this.input = find(".chat-entry input");
    this.buttons = Object.fromEntries([...panel.querySelectorAll("button")].map((button) => [button.dataset.button, button]));
    for (const [name, icon] of Object.entries(ICONS)) {
      this.buttons[name].innerHTML = `<svg viewBox="0 0 21 21" aria-hidden="true">${icon}</svg>`;
    }
    this.listen();
    this.split(Number(localStorage.getItem(SPLIT_KEY)) || 0.38);
  }

  /** Répond aux demandes du jeu adressées à la page ; undefined pour les autres. */
  answer(resource, options) {
    const url = new URL(resource instanceof Request ? resource.url : resource, location.href);
    if (url.origin !== location.origin) return undefined;
    if (url.pathname.endsWith("/chat-panel/send")) return this.receive(resource, options);
    if (url.pathname.endsWith("/chat-panel/receive")) return this.wait();
    return undefined;
  }

  async receive(resource, options) {
    const body = resource instanceof Request ? await resource.text() : await new Response(options?.body).text();
    for (const event of readEvents(body)) this.actions[event.action]?.call(this, event);
    return new Response("done=1");
  }

  // Une seule demande attend à la fois : une nouvelle vient d'une autre barre du jeu, l'ancienne s'arrête là.
  wait() {
    this.reply?.({ action: "stop" });
    return new Promise((ok) => {
      this.reply = (gesture) => {
        this.reply = undefined;
        ok(new Response(new URLSearchParams(gesture).toString()));
      };
      this.flush();
    });
  }

  tell(action, fields) {
    this.gestures.push({ action, ...fields });
    this.flush();
  }

  flush() {
    if (this.reply && this.gestures.length) this.reply(this.gestures.shift());
  }

  // Ce que le jeu envoie
  actions = {
    // Une nouvelle barre du jeu : elle ne sait pas encore si le panneau est affiché
    // waiting : le joueur n'est pas encore en jeu, le panneau est vide et ne sert à rien d'autre qu'à se montrer
    start({ filters, prefix, maxLength, waiting }) {
      const isWaiting = waiting === "1";
      this.gestures = [];
      this.isShown = undefined;
      this.input.maxLength = Number(maxLength);
      this.input.value = "";
      this.input.disabled = this.buttons.prefix.disabled = isWaiting;
      this.filters.replaceChildren(...filters.split("|").map((line) => {
        const [type, ...label] = line.split(":");
        const box = document.createElement("input");
        box.type = "checkbox";
        box.dataset.type = type;
        box.title = label.join(":").replace(/\s*\n\s*/g, "\n");
        box.style.backgroundColor = FILTER_COLORS[type];
        box.disabled = isWaiting;
        return box;
      }));
      this.actions.prefix.call(this, { prefix });
    },
    layout({ wanted, onRight, limited, dark }) {
      this.panel.classList.toggle("dark", dark === "1");
      Object.assign(this.state, { wanted: wanted === "1", isOnRight: onRight === "1", isLimited: limited === "1" });
      this.arrange();
    },
    state({ visible, times, scrolling }) {
      const types = visible.split(",");
      this.state.visible = new Set(types.flatMap((value, type) => value === "1" ? [String(type)] : []));
      this.state.isScrolling = scrolling === "1";
      for (const box of this.filters.children) box.checked = this.state.visible.has(box.dataset.type);
      this.panel.classList.toggle("without-times", times !== "1");
      this.refresh();
    },
    message(message) {
      this.addMessage(message);
    },
    clear() {
      this.information.replaceChildren();
      this.conversation.replaceChildren();
    },
    prefix({ prefix }) {
      this.buttons.prefix.textContent = prefix || "/s";
    },
    input({ text, sent }) {
      // Réponse à une touche : le joueur a pu continuer à taper entre-temps
      if (sent !== undefined && this.input.value !== sent) return;
      this.input.value = text;
      this.input.setSelectionRange(text.length, text.length);
    },
    insert({ text }) {
      this.focusInput();
      this.input.value += text;
    },
    type({ text }) {
      const typed = this.typing.take(text);
      if (!typed) return;
      this.focusInput();
      this.input.value += typed;
    },
    focus() {
      this.focusInput();
    },
  };

  addMessage({ type, color, darkColor, time, text }) {
    const line = document.createElement("div");
    line.className = "chat-message";
    line.dataset.type = type;
    setColors(line, color, darkColor);
    if (time) {
      const clock = document.createElement("span");
      clock.className = "chat-time";
      clock.textContent = time;
      line.append(clock);
    }
    copyMessage(this.parser.parseFromString(text, "text/html").body, line, document);
    this.showMessage(line);
    const list = Number(type) === INFORMATION || Number(type) === COMMANDS ? this.information : this.conversation;
    this.keepBottom(list, () => {
      list.append(line);
      if (list.childElementCount > MAX_MESSAGES) list.firstElementChild.remove();
    });
  }

  // Un joueur remonté pour lire garde sa place
  keepBottom(list, change) {
    const isAtBottom = list.scrollHeight - list.scrollTop - list.clientHeight < BOTTOM_MARGIN;
    change();
    if (isAtBottom && this.state.isScrolling !== false) list.scrollTop = list.scrollHeight;
  }

  showMessage(line) {
    const searched = this.search.hidden ? "" : simplify(this.search.value.trim());
    line.hidden = !this.state.visible.has(line.dataset.type) || !simplify(line.textContent).includes(searched);
  }

  refresh() {
    for (const list of [this.information, this.conversation]) {
      this.keepBottom(list, () => [...list.children].forEach((line) => this.showMessage(line)));
    }
  }

  /** La place du jeu et du panneau réunis. */
  getSpace() {
    return { width: innerWidth, height: innerHeight };
  }

  place(layout) {
    this.game.style.width = layout ? layout.game + "px" : "";
    this.game.style.left = layout && !this.state.isOnRight ? layout.panel + "px" : "";
    this.panel.style.width = layout ? layout.panel + "px" : "";
  }

  arrange() {
    const { width, height } = this.getSpace();
    const layout = this.state.wanted ? computeLayout(width, height, this.state.isLimited) : undefined;
    this.panel.hidden = !layout;
    this.panel.classList.toggle("on-right", this.state.isOnRight === true);
    this.place(layout);
    if (this.isShown === Boolean(layout)) return;
    const wasShown = this.isShown;
    this.isShown = Boolean(layout);
    if (wasShown && this.panel.contains(document.activeElement)) this.focusGame();
    if (this.isShown || wasShown) this.tell("shown", { shown: this.isShown ? 1 : 0 });
    for (const list of [this.information, this.conversation]) list.scrollTop = list.scrollHeight;
  }

  split(ratio) {
    this.ratio = Math.min(0.85, Math.max(0.1, ratio));
    this.information.style.flexGrow = this.ratio;
    this.conversation.style.flexGrow = 1 - this.ratio;
  }

  focusInput() {
    if (!this.isShown || document.activeElement === this.input) return;
    this.releaseKeys();
    this.input.focus();
    this.input.setSelectionRange(this.input.value.length, this.input.value.length);
  }

  focusGame() {
    this.game.querySelector("ruffle-player, ruffle-embed")?.focus();
  }

  // Un menu du jeu s'ouvre sous la souris : elle est amenée au bord du jeu, à la hauteur du clic dans le panneau.
  moveGameMouse(clientY) {
    const player = this.game.querySelector("ruffle-player, ruffle-embed");
    const canvas = player?.shadowRoot?.querySelector("canvas");
    if (!canvas) return;
    const { left, right } = canvas.getBoundingClientRect();
    canvas.dispatchEvent(new PointerEvent("pointermove", {
      clientX: this.state.isOnRight ? right - 4 : left + 4, clientY, bubbles: true, composed: true, pointerType: "mouse",
    }));
  }

  listen() {
    const { panel, input, search, buttons, divider } = this;
    addEventListener("resize", () => this.arrange());
    addEventListener("keydown", (event) => {
      const isText = event.key.length === 1 && !event.ctrlKey && !event.metaKey;
      if (this.isShown && isText && this.game.contains(document.activeElement)) this.typing.add(event.key);
    }, true);
    panel.addEventListener("pointerdown", () => this.tell("closeMenu"));
    panel.addEventListener("click", (event) => this.onClick(event));
    // Clic droit : le menu du navigateur, pour copier. Le jeu n'en a pas ici.
    this.filters.addEventListener("change", ({ target }) => {
      this.tell("filter", { type: target.dataset.type, selected: target.checked ? 1 : 0 });
    });
    buttons.search.addEventListener("click", () => this.toggleSearch(search.hidden));
    buttons.clear.addEventListener("click", () => {
      this.actions.clear.call(this);
      this.tell("clear");
    });
    buttons.side.addEventListener("click", () => this.tell("changeSide"));
    buttons.prefix.addEventListener("click", () => this.tell("prefixMenu"));
    search.addEventListener("input", () => this.refresh());
    search.addEventListener("keydown", (event) => {
      if (event.key === "Escape") this.toggleSearch(false);
    });
    input.addEventListener("keydown", (event) => this.onKey(event));

    divider.addEventListener("pointerdown", (event) => {
      event.preventDefault();
      divider.setPointerCapture(event.pointerId);
    });
    divider.addEventListener("pointermove", (event) => {
      if (!divider.hasPointerCapture(event.pointerId)) return;
      const { top } = this.information.getBoundingClientRect();
      const { bottom } = this.conversation.getBoundingClientRect();
      this.split((event.clientY - top) / (bottom - top));
    });
    divider.addEventListener("pointerup", () => localStorage.setItem(SPLIT_KEY, this.ratio.toFixed(3)));
  }

  onClick(event) {
    const link = event.target.closest("a[data-parameters]");
    if (getSelection().toString() && this.panel.contains(getSelection().anchorNode)) return;    // il copie du texte
    if (link || event.target.closest("[data-button=prefix]")) this.moveGameMouse(event.clientY);
    if (link) this.tell("link", { parameters: link.dataset.parameters });
    // Les touches vont au jeu, comme après un clic sur l'ancien tchat, sauf dans un champ
    if (document.activeElement !== this.input && document.activeElement !== this.search) this.focusGame();
  }

  toggleSearch(isShown) {
    this.search.hidden = !isShown;
    this.search.value = "";
    this.refresh();
    if (isShown) this.search.focus();
    else this.focusInput();
  }

  onKey(event) {
    event.stopPropagation();    // le jeu, qui écoute toute la page, ne doit pas la voir en plus
    if (event.isComposing) return;
    if (event.key === "Escape") {
      event.preventDefault();
      this.focusGame();
      return;
    }
    if (!isGameKey(event)) return;
    event.preventDefault();
    if (event.repeat && event.key === "Enter") return;
    const text = this.input.value;
    // Entrée vide la saisie tout de suite : ce que le joueur tape ensuite est un autre message
    if (event.key === "Enter") this.input.value = "";
    this.tell("key", {
      code: event.keyCode, character: event.key.length === 1 ? event.key.codePointAt(0) : 0,
      control: event.ctrlKey || event.metaKey ? 1 : 0, shift: event.shiftKey ? 1 : 0, text, left: this.input.value,
    });
  }
}
