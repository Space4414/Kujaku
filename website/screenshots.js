(() => {
  "use strict";
  const BASE = "https://raw.githubusercontent.com/Space4414/Kujaku/main/screenshots/";
  const GROUPS = [
    { title: "Explore & discover", hint: "The Kujaku experience", shots: [1,2,3,4] },
    { title: "The manga reader", hint: "Settle into the pages", shots: [5,6,7] },
    { title: "Kotatsu Sources", hint: "Built-in sources · refreshed UI", shots: [8,9,10,11] },
    { title: "Your app, your setup", hint: "More screens & preferences", shots: [12,13,14] }
  ];
  const FILES = {
    1:"screenshot%201.jpg",2:"screenshot%202.png",3:"screenshot%203.jpg",4:"screenshot%204.jpg",
    5:"screenshot%205.png",6:"screenshot%206.png",7:"screenshot%207.png",8:"screenshot%208.png",
    9:"screenshot%209.jpg",10:"screenshot%2010.jpg",11:"screenshot%2011.jpg",12:"screenshot%2012.jpg",
    13:"screenshot%2013.png",14:"screenshot%2014.png"
  };
  const root = document.getElementById("shots-accordion");
  if (!root) return;
  GROUPS.forEach((group, index) => {
    const details = document.createElement("details");
    details.className = "shots-group";
    const summary = document.createElement("summary");
    const number = document.createElement("span");
    number.className = "shots-group-number";
    number.textContent = String(index + 1).padStart(2, "0");
    const title = document.createElement("span");
    title.className = "shots-group-title";
    title.textContent = group.title;
    const hint = document.createElement("span");
    hint.className = "shots-group-hint";
    hint.textContent = group.hint;
    const chevron = document.createElement("span");
    chevron.className = "shots-group-chevron";
    chevron.setAttribute("aria-hidden", "true");
    chevron.textContent = "+";
    summary.append(number,title,hint,chevron);
    details.appendChild(summary);
    const gallery = document.createElement("div");
    gallery.className = "shots-gallery";
    group.shots.forEach(n => {
      const figure = document.createElement("figure");
      const image = new Image();
      image.src = BASE + FILES[n];
      image.alt = "Kujaku app screenshot " + n;
      image.loading = "lazy";
      image.decoding = "async";
      image.draggable = false;
      const caption = document.createElement("figcaption");
      caption.textContent = "KUJAKU / SCREEN " + String(n).padStart(2,"0");
      figure.append(image,caption);
      gallery.appendChild(figure);
    });
    details.appendChild(gallery);
    root.appendChild(details);
  });
  // Keep the gallery tidy: only one feature section stays expanded at a time.
  root.addEventListener("toggle", event => {
    const opened = event.target;
    if (!(opened instanceof HTMLDetailsElement) || !opened.open) return;
    root.querySelectorAll(".shots-group[open]").forEach(item => {
      if (item !== opened) item.open = false;
    });
  }, true);
})();