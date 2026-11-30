// MediBot chat page. Every text from the server is shown with textContent, never as HTML.
"use strict";

const messages = document.getElementById("messages");
const form = document.getElementById("chat");
const input = document.getElementById("message");
const sendButton = document.getElementById("send");
let csrf = "";

function add(kind, text) {
  const item = document.createElement("div");
  item.className = "msg " + kind;
  item.textContent = text;
  messages.appendChild(item);
  messages.scrollTop = messages.scrollHeight;
  return item;
}

function loginAgain() {
  add("notice", "Your login ended. Logging you in again...");
  setTimeout(() => window.location.assign("/login"), 800);
}

async function loadMe() {
  const response = await fetch("/api/me", { credentials: "same-origin" });
  if (response.status === 401) {
    window.location.assign("/login");
    return;
  }
  const me = await response.json();
  csrf = me.csrf;
  document.getElementById("email").textContent = me.email;
}

function show(event) {
  if (event.type === "notice") add("notice", event.text);
  else if (event.type === "answer") add("bot", event.text);
  else if (event.type === "error") add("error", event.text);
  else if (event.type === "login_required") loginAgain();
}

async function send(text) {
  add("user", text);
  const thinking = add("thinking", "MediBot is thinking...");
  sendButton.disabled = true;
  input.disabled = true;
  try {
    const response = await fetch("/chat", {
      method: "POST",
      credentials: "same-origin",
      headers: { "Content-Type": "application/json", "X-CSRF-Token": csrf },
      body: JSON.stringify({ message: text }),
    });
    if (response.status === 401) {
      loginAgain();
      return;
    }
    if (!response.ok) {
      const body = await response.json().catch(() => ({}));
      add("error", body.error || "Something went wrong (" + response.status + ").");
      return;
    }
    // One JSON object per line; notices (such as "approve on your phone") arrive before the answer.
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffered = "";
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      buffered += decoder.decode(value, { stream: true });
      let newline;
      while ((newline = buffered.indexOf("\n")) >= 0) {
        const line = buffered.slice(0, newline).trim();
        buffered = buffered.slice(newline + 1);
        if (line) show(JSON.parse(line));
      }
    }
  } catch (error) {
    add("error", "MediBot could not be reached.");
  } finally {
    thinking.remove();
    sendButton.disabled = false;
    input.disabled = false;
    input.focus();
  }
}

form.addEventListener("submit", (event) => {
  event.preventDefault();
  const text = input.value.trim();
  if (!text) return;
  input.value = "";
  send(text);
});

input.addEventListener("keydown", (event) => {
  if (event.key === "Enter" && !event.shiftKey) {
    event.preventDefault();
    form.requestSubmit();
  }
});

document.getElementById("logout").addEventListener("click", async () => {
  await fetch("/logout", { method: "POST", credentials: "same-origin", headers: { "X-CSRF-Token": csrf } });
  document.body.textContent = "";
  const done = document.createElement("main");
  done.className = "notice-page";
  done.textContent = "You are logged out of MediBot.";
  document.body.appendChild(done);
});

loadMe();
