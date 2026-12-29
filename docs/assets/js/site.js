/* Birthday Adapter — shared site behaviour */
(() => {
  'use strict';

  /* Header scroll state -------------------------------------------------- */
  const header = document.querySelector('.site-header');

  if (header) {
    const updateHeader = () => {
      header.classList.toggle('is-scrolled', window.scrollY > 8);
    };

    updateHeader();
    window.addEventListener('scroll', updateHeader, { passive: true });
  }

  /* Screenshot gallery + lightbox --------------------------------------- */
  const gallery = document.querySelector('[data-gallery]');

  if (!gallery) return;

  const shotButtons = Array.from(document.querySelectorAll('[data-shot]'));
  const viewport = gallery.matches('[data-carousel-viewport]')
    ? gallery
    : gallery.querySelector('[data-carousel-viewport]');
  const prevControl = document.querySelector('[data-carousel-prev]');
  const nextControl = document.querySelector('[data-carousel-next]');

  const lightbox = document.getElementById('lightbox');
  const lightboxImage = document.getElementById('lightboxImage');
  const lightboxCaption = document.getElementById('lightboxCaption');
  const lightboxCounter = document.getElementById('lightboxCounter');
  const lightboxClose = document.getElementById('lightboxClose');
  const lightboxPrev = document.getElementById('lightboxPrev');
  const lightboxNext = document.getElementById('lightboxNext');

  let activeShots = shotButtons;
  let currentIndex = -1;
  let lastFocused = null;

  /* Horizontal carousel controls ---------------------------------------- */
  const updateCarouselControls = () => {
    if (!viewport || !prevControl || !nextControl) return;

    const maxScroll = Math.max(0, viewport.scrollWidth - viewport.clientWidth);
    const snapTolerance = 12;
    const atStart = viewport.scrollLeft <= snapTolerance;
    const atEnd = viewport.scrollLeft >= maxScroll - snapTolerance;

    prevControl.disabled = atStart;
    nextControl.disabled = atEnd || maxScroll <= 2;
  };

  const scrollCarousel = (direction) => {
    if (!viewport) return;

    const firstShot = gallery.querySelector('.shot');
    if (!firstShot) return;

    const styles = window.getComputedStyle(viewport.querySelector('.shots-track') || viewport);
    const gap = parseFloat(styles.columnGap || styles.gap) || 22;
    const step = firstShot.getBoundingClientRect().width + gap;

    viewport.scrollBy({ left: step * direction, behavior: 'smooth' });
  };

  if (viewport && prevControl && nextControl) {
    prevControl.addEventListener('click', () => scrollCarousel(-1));
    nextControl.addEventListener('click', () => scrollCarousel(1));
    viewport.addEventListener('scroll', updateCarouselControls, { passive: true });
    window.addEventListener('resize', updateCarouselControls, { passive: true });
    updateCarouselControls();
  }

  /* Drag-to-scroll for mouse users --------------------------------------- */
  if (viewport) {
    const dragThreshold = 6;
    let dragState = null;
    let suppressClick = false;

    const endDrag = (event) => {
      if (!dragState) return;
      if (event && event.pointerId !== dragState.pointerId) return;

      const { pointerId, moved } = dragState;
      dragState = null;
      viewport.classList.remove('is-dragging');

      if (viewport.hasPointerCapture?.(pointerId)) {
        viewport.releasePointerCapture(pointerId);
      }

      if (moved) {
        suppressClick = true;
        window.setTimeout(() => {
          suppressClick = false;
        }, 0);
      }
    };

    viewport.addEventListener('pointerdown', (event) => {
      if (event.pointerType !== 'mouse' || event.button !== 0) return;

      dragState = {
        pointerId: event.pointerId,
        startX: event.clientX,
        startY: event.clientY,
        startScroll: viewport.scrollLeft,
        moved: false,
      };
      suppressClick = false;
    });

    window.addEventListener('pointermove', (event) => {
      if (!dragState || event.pointerId !== dragState.pointerId) return;

      const deltaX = event.clientX - dragState.startX;
      const deltaY = event.clientY - dragState.startY;

      if (!dragState.moved) {
        if (Math.abs(deltaX) < dragThreshold || Math.abs(deltaX) <= Math.abs(deltaY)) return;
        dragState.moved = true;
        viewport.classList.add('is-dragging');
        try {
          viewport.setPointerCapture(event.pointerId);
        } catch {
          /* Pointer capture is an enhancement; dragging still works without it. */
        }
      }

      if (event.cancelable) event.preventDefault();
      viewport.scrollLeft = dragState.startScroll - deltaX;
    });

    window.addEventListener('pointerup', endDrag);
    window.addEventListener('pointercancel', endDrag);
    window.addEventListener('blur', () => endDrag());

    viewport.addEventListener('dragstart', (event) => event.preventDefault());

    viewport.addEventListener(
      'click',
      (event) => {
        if (!suppressClick) return;
        suppressClick = false;
        event.preventDefault();
        event.stopPropagation();
      },
      true
    );
  }

  /* Lightbox ------------------------------------------------------------- */
  if (!lightbox || !lightboxImage || !lightboxClose || !lightboxPrev || !lightboxNext) return;

  const isLightboxOpen = () => lightbox.classList.contains('is-open');

  const updateLightbox = (index) => {
    if (index < 0 || index >= activeShots.length) return;

    currentIndex = index;
    const trigger = activeShots[currentIndex];
    const sourceImage = trigger.querySelector('img');
    const caption = trigger.dataset.caption || '';

    if (sourceImage) {
      lightboxImage.src = sourceImage.currentSrc || sourceImage.src;
      lightboxImage.alt = sourceImage.alt || caption;
    }

    if (lightboxCaption) lightboxCaption.textContent = caption;
    if (lightboxCounter) lightboxCounter.textContent = `${currentIndex + 1} / ${activeShots.length}`;

    lightboxPrev.disabled = currentIndex === 0;
    lightboxNext.disabled = currentIndex === activeShots.length - 1;
  };

  const openLightbox = (trigger) => {
    const group = trigger.closest('[data-lightbox-group]');
    activeShots = group
      ? shotButtons.filter((button) => button.closest('[data-lightbox-group]') === group)
      : shotButtons;

    lastFocused = document.activeElement;
    updateLightbox(activeShots.indexOf(trigger));
    lightbox.classList.add('is-open');
    lightbox.removeAttribute('inert');
    lightbox.setAttribute('aria-hidden', 'false');
    document.body.classList.add('is-locked');
    // Force the new visibility state to apply before moving focus into the dialog.
    void lightbox.offsetWidth;
    lightboxClose.focus({ preventScroll: true });
  };

  const closeLightbox = () => {
    if (!isLightboxOpen()) return;

    lightbox.classList.remove('is-open');
    lightbox.setAttribute('aria-hidden', 'true');
    lightbox.setAttribute('inert', '');
    document.body.classList.remove('is-locked');

    if (lastFocused && typeof lastFocused.focus === 'function') {
      lastFocused.focus({ preventScroll: true });
    }
  };

  shotButtons.forEach((button) => {
    button.addEventListener('click', () => openLightbox(button));
  });

  lightboxClose.addEventListener('click', closeLightbox);

  lightboxPrev.addEventListener('click', () => {
    if (currentIndex > 0) updateLightbox(currentIndex - 1);
  });

  lightboxNext.addEventListener('click', () => {
    if (currentIndex < activeShots.length - 1) updateLightbox(currentIndex + 1);
  });

  lightbox.addEventListener('click', (event) => {
    if (event.target === lightbox) closeLightbox();
  });

  document.addEventListener('keydown', (event) => {
    if (!isLightboxOpen()) return;

    if (event.key === 'Escape') {
      event.preventDefault();
      closeLightbox();
      return;
    }

    if (event.key === 'ArrowLeft' && currentIndex > 0) {
      event.preventDefault();
      updateLightbox(currentIndex - 1);
      return;
    }

    if (event.key === 'ArrowRight' && currentIndex < activeShots.length - 1) {
      event.preventDefault();
      updateLightbox(currentIndex + 1);
      return;
    }

    if (event.key === 'Tab') {
      const focusable = Array.from(lightbox.querySelectorAll('button:not([disabled])'));
      if (!focusable.length) return;

      const first = focusable[0];
      const last = focusable[focusable.length - 1];

      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last.focus();
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first.focus();
      }
    }
  });
})();
