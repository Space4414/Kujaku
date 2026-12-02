(() => {
  "use strict";

  /* ============  EDIT THIS PART  ============
     Images live in  website/screenshots/  (already compressed to WebP).
     List them here in the order you want them shown.
       src      file name inside website/screenshots/
       ratio    width/height of the image, so nothing gets cropped
       alt      short description (for screen readers)
       caption  text shown under the slider ("" for none)
       wide     true for landscape images such as the Discord card          */
  const BASE = "https://raw.githubusercontent.com/Space4414/Kujaku/main/screenshots/";
  const SHOTS = [
    { src: "screenshot%201.jpg", alt: "Kujaku app screenshot 1", caption: "Kujaku · 01 / 14" },
    { src: "screenshot%202.png", alt: "Kujaku app screenshot 2", caption: "Kujaku · 02 / 14" },
    { src: "screenshot%203.jpg", alt: "Kujaku app screenshot 3", caption: "Kujaku · 03 / 14" },
    { src: "screenshot%204.jpg", alt: "Kujaku app screenshot 4", caption: "Kujaku · 04 / 14" },
    { src: "screenshot%205.png", alt: "Kujaku app screenshot 5", caption: "Kujaku · 05 / 14" },
    { src: "screenshot%206.png", alt: "Kujaku app screenshot 6", caption: "Kujaku · 06 / 14" },
    { src: "screenshot%207.png", alt: "Kujaku app screenshot 7", caption: "Kujaku · 07 / 14" },
    { src: "screenshot%208.png", alt: "Kujaku app screenshot 8", caption: "Kujaku · 08 / 14" },
    { src: "screenshot%209.jpg", alt: "Kujaku app screenshot 9", caption: "Kujaku · 09 / 14" },
    { src: "screenshot%2010.jpg", alt: "Kujaku app screenshot 10", caption: "Kujaku · 10 / 14" },
    { src: "screenshot%2011.jpg", alt: "Kujaku app screenshot 11", caption: "Kujaku · 11 / 14" },
    { src: "screenshot%2012.jpg", alt: "Kujaku app screenshot 12", caption: "Kujaku · 12 / 14" },
    { src: "screenshot%2013.png", alt: "Kujaku app screenshot 13", caption: "Kujaku · 13 / 14" },
    { src: "screenshot%2014.png", alt: "Kujaku app screenshot 14", caption: "Kujaku · 14 / 14" }
  ];
  /* ========================================= */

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
