// SPDX-License-Identifier: GPL-3.0-or-later
// Study Trail: small, transparent rewards for showing up to review.

var STUDY_TRAIL_DAILY_GOAL = 20;
var STUDY_TRAIL_REVIEW_XP = 8;
var STUDY_TRAIL_GOAL_BONUS_XP = 32;
var STUDY_TRAIL_FIRST_LEVEL_XP = 120;
var STUDY_TRAIL_LEVEL_STEP_XP = 30;

function studyTrailDayKey(date) {
  var year = date.getFullYear();
  var month = String(date.getMonth() + 1);
  var day = String(date.getDate());
  return year + "-" + (month.length < 2 ? "0" : "") + month + "-" + (day.length < 2 ? "0" : "") + day;
}

function studyTrailNewState(today) {
  return {
    version: 1,
    day: today,
    todayReviews: 0,
    totalReviews: 0,
    totalXp: 0,
    goalAwardedDay: "",
    activeDays: []
  };
}

function studyTrailCount(value) {
  var count = Number(value);
  return isFinite(count) && count > 0 ? Math.floor(count) : 0;
}

function studyTrailLoadState(now) {
  var today = studyTrailDayKey(now);
  var state = studyTrailNewState(today);
  var saved = AnkiPlug.getData("state");

  if (saved) {
    try {
      var parsed = JSON.parse(saved);
      if (parsed && typeof parsed === "object") {
        state.day = typeof parsed.day === "string" ? parsed.day : today;
        state.todayReviews = studyTrailCount(parsed.todayReviews);
        state.totalReviews = studyTrailCount(parsed.totalReviews);
        state.totalXp = studyTrailCount(parsed.totalXp);
        state.goalAwardedDay = typeof parsed.goalAwardedDay === "string" ? parsed.goalAwardedDay : "";
        state.activeDays = parsed.activeDays instanceof Array ? parsed.activeDays : [];
      }
    } catch (ignore) {
      state = studyTrailNewState(today);
    }
  }

  if (state.day !== today) {
    state.day = today;
    state.todayReviews = 0;
    state.goalAwardedDay = "";
  }

  var cutoff = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 6);
  var firstDay = studyTrailDayKey(cutoff);
  var recentDays = [];
  for (var i = 0; i < state.activeDays.length; i++) {
    var day = state.activeDays[i];
    if (typeof day === "string" && day >= firstDay && day <= today && recentDays.indexOf(day) === -1) {
      recentDays.push(day);
    }
  }
  state.activeDays = recentDays;
  return state;
}

function studyTrailLevel(totalXp) {
  // Sum of the level costs forms an arithmetic series, so this stays quick for long-time users.
  var offset = Math.max(0, Math.floor((Math.sqrt(11025 + 60 * totalXp) - 105) / 30));
  var spent = 120 * offset + 15 * offset * (offset - 1);

  while (offset > 0 && spent > totalXp) {
    offset--;
    spent = 120 * offset + 15 * offset * (offset - 1);
  }

  var needed = STUDY_TRAIL_FIRST_LEVEL_XP + STUDY_TRAIL_LEVEL_STEP_XP * offset;
  while (totalXp - spent >= needed) {
    spent += needed;
    offset++;
    needed = STUDY_TRAIL_FIRST_LEVEL_XP + STUDY_TRAIL_LEVEL_STEP_XP * offset;
  }

  return { level: offset + 1, into: totalXp - spent, needed: needed };
}

function studyTrailSummary(state) {
  var level = studyTrailLevel(state.totalXp);
  return "Level " + level.level + " · " + state.todayReviews + "/" + STUDY_TRAIL_DAILY_GOAL +
    " today · " + state.activeDays.length + "/7 days · " + state.totalXp + " XP";
}

function studyTrailSaveState(state) {
  AnkiPlug.setData("state", JSON.stringify(state));
  AnkiPlug.setData("summary", studyTrailSummary(state));
  AnkiPlug.setData("progress", String(Math.min(state.todayReviews / STUDY_TRAIL_DAILY_GOAL, 1)));
}

function studyTrailRecordReview(rawPayload) {
  var event;
  try {
    event = JSON.parse(rawPayload || "{}");
  } catch (ignore) {
    return;
  }
  if (!event || typeof event.cardId !== "string" || !event.cardId) return;

  var now = new Date();
  var today = studyTrailDayKey(now);
  var state = studyTrailLoadState(now);
  var previousLevel = studyTrailLevel(state.totalXp).level;
  state.todayReviews++;
  state.totalReviews++;
  state.totalXp += STUDY_TRAIL_REVIEW_XP;

  if (state.activeDays.indexOf(today) === -1) state.activeDays.push(today);
  state.activeDays.sort();

  var goalJustMet = state.todayReviews >= STUDY_TRAIL_DAILY_GOAL && state.goalAwardedDay !== today;
  if (goalJustMet) {
    state.goalAwardedDay = today;
    state.totalXp += STUDY_TRAIL_GOAL_BONUS_XP;
  }

  studyTrailSaveState(state);

  var currentLevel = studyTrailLevel(state.totalXp).level;
  if (currentLevel > previousLevel) {
    AnkiPlug.toast("Study Trail · Level " + currentLevel + " reached" + (goalJustMet ? " · daily target met" : ""));
  } else if (goalJustMet) {
    AnkiPlug.toast("Daily target met · " + STUDY_TRAIL_DAILY_GOAL + " reviews · +" + STUDY_TRAIL_GOAL_BONUS_XP + " XP");
  } else if (state.todayReviews % 5 === 0) {
    AnkiPlug.toast("Study Trail · " + studyTrailSummary(state));
  }
}

function studyTrailShowStatus() {
  var state = studyTrailLoadState(new Date());
  studyTrailSaveState(state);
  AnkiPlug.toast("Study Trail · " + studyTrailSummary(state));
}

var hooks = {
  onDeckOpen: function () {
    studyTrailShowStatus();
  },
  onReview: function (payloadJson) {
    studyTrailRecordReview(payloadJson);
  },
  onTest: function () {
    studyTrailShowStatus();
  }
};
