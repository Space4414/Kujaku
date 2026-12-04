(() => {
  "use strict";

  /* ============  EDIT THIS PART  ============
     Images are loaded from the  screenshots/  folder of the GitHub repo (main branch).
     Each group is one folder inside screenshots/ and gets its own button above the slider.
       name   short label for the button and the captions
       dir    folder name inside screenshots/  ("" = directly inside screenshots/)
       files  file names without ".png", in the order you want them shown.
              Use ["file name", "Caption"] if the caption should differ from the file name.
     Landscape images (like the Discord card) are detected automatically.        */
  const BASE = "https://raw.githubusercontent.com/Space4414/Kujaku/main/screenshots/";
  const GROUPS = [
    { name: "UI", dir: "UI",
      files: ["UI 1", "UI 2", "UI 3", "UI 4"] },
    { name: "Local Mode", dir: "Local Mode",
      files: ["Local Mode 1", "Local Mode Homescreen"] },
    { name: "Kotatsu Sources", dir: "Kotatsu Sources",
      files: ["Kotatsu Source UI 1", "Kotatsu Source UI 2", "Kotatsu Source's List"] },
    { name: "Manga Reader", dir: "Manga Page & Manga Reader",
      files: ["Manga Page", "Manga Reader 1", "Manga Reader 2", "Reader Settings 1", "Reader Settings 2"] },
    { name: "AniList", dir: "Anilist Stats, Tracking & List Editor",
      files: ["List Editor", "Overall Stats", "User's Activity", "User's Anime List",
              "User's Detailed Stats", "User's Manga List"] },
    { name: "Discord", dir: "",
      files: [["screenshot 14", "Discord Rich Presence"]] }
  ];
  /* ========================================= */

  const enc = (s) => encodeURIComponent(s).replace(/'/g, "%27");
  const SHOTS = [];
  GROUPS.forEach((g, gi) => {
    const lead = g.name.toLowerCase().split(" ")[0];
    g.files.forEach((f) => {
      const file = Array.isArray(f) ? f[0] : f;
      const label = Array.isArray(f) ? f[1] : f;
      SHOTS.push({
        group: gi,
        src: (g.dir ? enc(g.dir) + "/" : "") + enc(file + ".png"),
        alt: "Kujaku screenshot: " + label,
        caption: label.toLowerCase().indexOf(lead) === 0 ? label : g.name + " · " + label
      });
    });
  });

  const section = document.getElementById("screenshots");
  if (!section) return;
  const track = section.querySelector(".shots-track");
  const prevBtn = section.querySelector(".shots-btn.prev");
  const nextBtn = section.querySelector(".shots-btn.next");
  const dotsHost = section.querySelector(".shots-dots");
  const captionEl = section.querySelector(".shots-caption");
  if (!track || !SHOTS.length) return;

  const reduceMotion =
    window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  const slides = [];
  const dots = [];
  let active = 0;
  let ticking = false;
  let moved = false;

  SHOTS.forEach((shot, i) => {
    const fig = document.createElement("figure");
    fig.className = "shot" + (shot.wide ? " wide" : "");
    fig.setAttribute("role", "group");
    fig.setAttribute("aria-roledescription", "slide");
    fig.setAttribute("aria-label", i + 1 + " of " + SHOTS.length);


    const img = new Image();
    img.src = BASE + shot.src;
    img.alt = shot.alt || "Kujaku screenshot " + (i + 1);
    img.decoding = "async";
    img.loading = i < 3 ? "eager" : "lazy";
    img.draggable = false;
    img.addEventListener("load", () => {
      if (img.naturalWidth && img.naturalHeight) {
        fig.style.aspectRatio = img.naturalWidth + " / " + img.naturalHeight;
        fig.classList.toggle("wide", img.naturalWidth / img.naturalHeight > 1.25);
      }
    });
    img.addEventListener("error", () => fig.classList.add("is-missing"));
    fig.appendChild(img);
    fig.addEventListener("click", () => {
      if (!moved) goTo(i);
    });
    track.appendChild(fig);
    slides.push(fig);

    if (dotsHost) {
      const dot = document.createElement("button");
      dot.type = "button";
      dot.className = "shots-dot";
      dot.setAttribute("aria-label", "Go to screenshot " + (i + 1));
      dot.addEventListener("click", () => goTo(i));
      dotsHost.appendChild(dot);
      dots.push(dot);
    }
  });

  // category buttons: jump to the first screenshot of a group
  const chips = [];
  const bar = document.createElement("div");
  const viewport = section.querySelector(".shots-viewport");
  if (viewport && GROUPS.length > 1) {
    bar.className = "shots-groups";
    bar.setAttribute("role", "group");
    bar.setAttribute("aria-label", "Screenshot categories");
    GROUPS.forEach((g, gi) => {
      const chip = document.createElement("button");
      chip.type = "button";
      chip.className = "shots-chip";
      chip.textContent = g.name;
      chip.addEventListener("click", () => goTo(SHOTS.findIndex((s) => s.group === gi)));
      bar.appendChild(chip);
      chips.push(chip);
    });
    viewport.parentNode.insertBefore(bar, viewport);
  }

  function goTo(index, smooth = true) {
    const i = Math.max(0, Math.min(slides.length - 1, index));
    const el = slides[i];
    const left = el.offsetLeft - (track.clientWidth - el.offsetWidth) / 2;
    track.scrollTo({
      left: Math.max(0, left),
      behavior: smooth && !reduceMotion ? "smooth" : "auto"
    });
  }

  function setActive(i) {
    active = i;
    slides.forEach((el, n) => el.classList.toggle("is-active", n === i));
    dots.forEach((d, n) => d.setAttribute("aria-current", n === i ? "true" : "false"));
    if (prevBtn) prevBtn.disabled = i === 0;
    if (nextBtn) nextBtn.disabled = i === slides.length - 1;
    if (captionEl) captionEl.textContent = SHOTS[i].caption || "";
    const g = SHOTS[i].group;
    chips.forEach((c, n) => c.setAttribute("aria-current", n === g ? "true" : "false"));
    // on phones the button row scrolls sideways; keep the active one in view (row only, never the page)
    if (chips[g] && bar.scrollWidth > bar.clientWidth) {
      bar.scrollTo({
        left: Math.max(0, chips[g].offsetLeft - (bar.clientWidth - chips[g].offsetWidth) / 2),
        behavior: reduceMotion ? "auto" : "smooth"
      });
    }
  }

  function update() {
    ticking = false;
    const mid = track.scrollLeft + track.clientWidth / 2;
    let best = 0;
    let bestDist = Infinity;
    slides.forEach((el, i) => {
      const dist = Math.abs(el.offsetLeft + el.offsetWidth / 2 - mid);
      if (dist < bestDist) {
        bestDist = dist;
        best = i;
      }
    });
    setActive(best);
  }

  track.addEventListener(
    "scroll",
    () => {
      if (!ticking) {
        ticking = true;
        requestAnimationFrame(update);
      }
    },
    { passive: true }
  );

  if (prevBtn) prevBtn.addEventListener("click", () => goTo(active - 1));
  if (nextBtn) nextBtn.addEventListener("click", () => goTo(active + 1));

  // keyboard: arrows, Home, End while the slider is focused
  track.addEventListener("keydown", (e) => {
    if (e.key === "ArrowRight") { e.preventDefault(); goTo(active + 1); }
    else if (e.key === "ArrowLeft") { e.preventDefault(); goTo(active - 1); }
    else if (e.key === "Home") { e.preventDefault(); goTo(0); }
    else if (e.key === "End") { e.preventDefault(); goTo(slides.length - 1); }
  });

  // mouse drag (touch screens already swipe natively)
  let down = false;
  let startX = 0;
  let startLeft = 0;
  let captured = false;
  track.addEventListener("pointerdown", (e) => {
    if (e.pointerType !== "mouse" || e.button !== 0) return;
    down = true;
    moved = false;
    captured = false;
    startX = e.clientX;
    startLeft = track.scrollLeft;
  });
  track.addEventListener("pointermove", (e) => {
    if (!down) return;
    const dx = e.clientX - startX;
    if (!moved && Math.abs(dx) > 5) {
      moved = true;
      track.classList.add("is-dragging");
      try { track.setPointerCapture(e.pointerId); captured = true; } catch (_) {}
    }
    if (moved) track.scrollLeft = startLeft - dx;
  });
  const endDrag = (e) => {
    if (!down) return;
    down = false;
    track.classList.remove("is-dragging");
    if (captured) {
      try { track.releasePointerCapture(e.pointerId); } catch (_) {}
    }
    if (moved) {
      update();
      goTo(active);
    }
    setTimeout(() => { moved = false; }, 0);
  };
  track.addEventListener("pointerup", endDrag);
  track.addEventListener("pointercancel", endDrag);
  track.addEventListener("pointerleave", (e) => { if (down && moved) endDrag(e); });

  window.addEventListener("resize", () => goTo(active, false));
  setActive(0);
})();
