// Règles du tchat du 16/9 (web/chat.js) qui se vérifient sans navigateur. Le reste l'est en jeu, par tests/play d'Emu129-client.
import assert from "node:assert/strict";
import test from "node:test";
import { Typing, computeLayout, copyMessage, isGameKey, readEvents, readableColor, setColors } from "../../web/chat.js";

class Element {
  constructor(name, attributes = {}, childNodes = []) {
    Object.assign(this, { nodeType: 1, localName: name, attributes, childNodes, dataset: {}, properties: {}, classes: [] });
    this.style = { setProperty: (key, value) => { this.properties[key] = value; } };
    this.classList = { add: (name) => this.classes.push(name) };
  }
  getAttribute(name) { return this.attributes[name] ?? null; }
  append(node) { this.childNodes.push(typeof node === "string" ? { nodeType: 3, data: node } : node); }
}
const text = (data) => ({ nodeType: 3, data });
const copy = (...nodes) => {
  const target = new Element("div");
  copyMessage(new Element("body", {}, nodes), target, { createElement: (name) => new Element(name) });
  return target.childNodes;
};

test("the panel takes the free place next to the game", () => {
  assert.deepEqual(computeLayout(1920, 1080, true), { panel: 479, game: 1441 });
});

test("the game shrinks to leave a minimum panel", () => {
  assert.deepEqual(computeLayout(1280, 720, true), { panel: 330, game: 950 });
  assert.deepEqual(computeLayout(1072, 720, true), { panel: 330, game: 742 });
});

test("no panel in a window too small for both", () => {
  assert.equal(computeLayout(1071, 720, true), undefined);
});

test("the width of the panel can be limited on a large screen", () => {
  assert.deepEqual(computeLayout(2000, 760, true), { panel: 493, game: 1507 });
  assert.deepEqual(computeLayout(2000, 760, false), { panel: 986, game: 1014 });
});

test("events of the game keep their order and special characters", () => {
  const body = new URLSearchParams({ count: 2, text1: "a&b=c + é", action1: "message", action0: "clear", other9: "x" });
  assert.deepEqual(readEvents(body.toString()), [{ action: "clear" }, { text: "a&b=c + é", action: "message" }]);
  assert.deepEqual(readEvents(""), []);
});

test("colors become readable on the black theme", () => {
  assert.equal(readableColor("#46DF46"), "#46DF46");
  assert.notEqual(readableColor("#000000"), "#000000");
  const element = new Element("span");
  setColors(element, "#0066FF", "5AA2FF");
  assert.deepEqual(element.properties, { "--light": "#0066FF", "--dark": "#5AA2FF" });
  const wrong = new Element("span");
  setColors(wrong, "red;background:url(x)");
  assert.deepEqual([wrong.properties, wrong.classes], [{}, []]);
});

test("the game only gets the keys it handles", () => {
  const key = (name, modifiers = {}) => isGameKey({ key: name, ...modifiers });
  for (const name of ["Enter", "ArrowUp", "ArrowDown", "Tab", "F1"]) assert.equal(key(name), true, name);
  for (const name of ["a", "ArrowLeft", "Backspace", "F5", "F12"]) assert.equal(key(name), false, name);
  assert.equal(key("g", { ctrlKey: true }), true);
  assert.equal(key("c", { ctrlKey: true }), false);
  assert.equal(key("@", { ctrlKey: true, altKey: true }), false);
});

test("messages keep links and styles, and nothing else", () => {
  const [bold, link, br, plain] = copy(
    new Element("b", {}, [text("Nom")]),
    new Element("a", { href: "asfunction:onHref,ShowPlayerPopupMenu,Nom" }, [text("lien")]),
    new Element("br"),
    new Element("a", { href: "javascript:alert(1)" }, [text("piège")]),
  );
  assert.equal(bold.localName, "b");
  assert.equal(link.dataset.parameters, "ShowPlayerPopupMenu,Nom");
  assert.deepEqual(link.attributes, {});
  assert.equal(br.localName, "br");
  assert.equal(plain.data, "piège");
});

test("unknown elements leave only their text", () => {
  assert.deepEqual(copy(new Element("img", { src: "x", onerror: "alert(1)" }), new Element("script", {}, [text("x")])), [text("x")]);
});

const typing = (keys) => {
  let now = 0;
  const typed = new Typing(() => now);
  for (const key of keys) typed.add(key);
  return { typed, wait: (ms) => { now += ms; } };
};

test("a sentence started in the game arrives whole and once", () => {
  const { typed } = typing("hello");
  assert.deepEqual([..."hello"].map((key) => typed.take(key)), ["hello", "", "", "", ""]);
});

test("what is typed while the chat takes the keyboard is not written again", () => {
  const { typed } = typing("on");
  assert.equal(typed.take("o"), "on");
  typed.add("y", true);
  assert.equal(typed.take("n"), "");
  assert.equal(typed.take("y"), "");
});

test("shortcuts typed before the sentence are left out", () => {
  const { typed } = typing("ison");
  assert.equal(typed.take("o"), "on");
  assert.equal(typed.take("n"), "");
});

test("old keys do not come back", () => {
  const { typed, wait } = typing("ab");
  wait(10_000);
  typed.add("b");
  assert.equal(typed.take("b"), "b");
  assert.equal(typed.take("z"), "z");
});
