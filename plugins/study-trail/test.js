// SPDX-License-Identifier: GPL-3.0-or-later

const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const source = fs.readFileSync(path.join(__dirname, "main.js"), "utf8");
const NativeDate = Date;

function createPlugin(startDate) {
  const stored = Object.create(null);
  const messages = [];
  let clock = startDate.getTime();

  class FixedDate extends NativeDate {
    constructor(...args) {
      super(...(args.length ? args : [clock]));
    }

    static now() {
      return clock;
    }
  }

  const sandbox = {
    AnkiPlug: {
      getData(key) {
        return Object.prototype.hasOwnProperty.call(stored, key) ? stored[key] : null;
      },
      setData(key, value) {
        stored[key] = value;
      },
      toast(message) {
        messages.push(message);
      },
      log() {},
    },
    Date: FixedDate,
  };

  vm.createContext(sandbox);
  vm.runInContext(source, sandbox, { filename: "main.js" });

  return {
    hooks: sandbox.hooks,
    messages,
    stored,
    setDay(year, month, day) {
      clock = new NativeDate(year, month, day, 12, 0, 0).getTime();
    },
  };
}

function answer(plugin, id, rating) {
  plugin.hooks.onReview(JSON.stringify({ cardId: String(id), rating }));
}

const plugin = createPlugin(new NativeDate(2026, 11, 1, 12, 0, 0));
plugin.hooks.onTest();
assert.match(plugin.messages.at(-1), /0\/20 today/);

const ratings = ["AGAIN", "HARD", "GOOD", "EASY"];
for (let i = 0; i < 20; i++) answer(plugin, i + 1, ratings[i % ratings.length]);

let state = JSON.parse(plugin.stored.state);
assert.equal(state.todayReviews, 20);
assert.equal(state.totalReviews, 20);
assert.equal(state.totalXp, 192); // equal review XP plus one daily-goal bonus
assert.equal(state.activeDays.length, 1);
assert.ok(plugin.messages.some((message) => message.includes("Daily target met")));
assert.match(plugin.stored.summary, /20\/20 today/);

answer(plugin, 21, "AGAIN");
state = JSON.parse(plugin.stored.state);
assert.equal(state.todayReviews, 21);
assert.equal(state.totalXp, 200); // the goal bonus is awarded only once per day

for (let day = 2; day <= 8; day++) {
  plugin.setDay(2026, 11, day);
  answer(plugin, day + 20, "GOOD");
}
state = JSON.parse(plugin.stored.state);
assert.equal(state.activeDays.length, 7);
assert.equal(state.todayReviews, 1);

plugin.hooks.onReview("not-json");
assert.equal(JSON.parse(plugin.stored.state).totalReviews, 28);

console.log("Study Trail plugin tests passed.");
