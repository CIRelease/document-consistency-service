// Minimal page behaviour; everything else is server-rendered and works without JavaScript.
// 1. Elements marked data-poll-status are polled every 3 seconds; the page reloads when the status changes.
// 2. <details data-src="…"> loads its server-rendered content the first time it is opened.
(function () {
	'use strict';

	var POLL_MS = 3000;

	function pollStatuses() {
		var elements = document.querySelectorAll('[data-poll-status]');
		if (elements.length === 0) {
			return;
		}
		var timer = setInterval(function () {
			elements.forEach(function (element) {
				fetch(element.dataset.statusUrl, { credentials: 'same-origin', headers: { Accept: 'text/plain' } })
					.then(function (response) {
						return response.ok ? response.text() : null;
					})
					.then(function (status) {
						if (status !== null && status.trim() !== element.dataset.status) {
							clearInterval(timer);
							window.location.reload();
						}
					})
					.catch(function () {
						// A missed poll is retried on the next tick.
					});
			});
		}, POLL_MS);
	}

	function loadDetailsOnOpen() {
		document.querySelectorAll('details[data-src]').forEach(function (details) {
			details.addEventListener('toggle', function () {
				if (!details.open || details.dataset.loaded === 'true') {
					return;
				}
				details.dataset.loaded = 'true';
				var target = details.querySelector('.lazy');
				fetch(details.dataset.src, { credentials: 'same-origin' })
					.then(function (response) {
						if (!response.ok) {
							throw new Error('HTTP ' + response.status);
						}
						return response.text();
					})
					.then(function (html) {
						target.innerHTML = html;
					})
					.catch(function () {
						details.dataset.loaded = 'false';
						target.textContent = 'This section could not be loaded. Close and open it to try again.';
					});
			});
		});
	}

	document.addEventListener('DOMContentLoaded', function () {
		pollStatuses();
		loadDetailsOnOpen();
	});
})();
