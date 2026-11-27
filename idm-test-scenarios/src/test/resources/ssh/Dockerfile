# A real OpenSSH server for SshCommandContainerTest (ITF-75). Test-only passwords.
FROM debian:bookworm-slim
RUN apt-get update \
 && apt-get install -y --no-install-recommends openssh-server csh procps \
 && rm -rf /var/lib/apt/lists/* \
 && mkdir -p /run/sshd /opt/notimeout \
 && ssh-keygen -A \
 && useradd -m -s /bin/sh tester && echo 'tester:fake-ssh-pw-1' | chpasswd \
 && useradd -m -s /bin/csh cshuser && echo 'cshuser:fake-ssh-pw-1' | chpasswd \
 && useradd -m -s /bin/sh stubborn && echo 'stubborn:fake-ssh-pw-1' | chpasswd \
 && printf '#!/bin/sh\n# a timeout that ignores its limit: only the backstop can end a command\n[ "$1" = "-k" ] && shift 2\nshift\nexec "$@"\n' > /opt/notimeout/timeout \
 && chmod 755 /opt/notimeout/timeout \
 && printf 'PasswordAuthentication yes\nKbdInteractiveAuthentication no\nMatch User stubborn\n    SetEnv PATH=/opt/notimeout:/usr/bin:/bin\n' > /etc/ssh/sshd_config.d/idmtest.conf
EXPOSE 22
CMD ["/usr/sbin/sshd", "-D", "-e"]
