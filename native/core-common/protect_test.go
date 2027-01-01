// SPDX-License-Identifier: GPL-3.0-or-later
package corecommon

import (
	"fmt"
	"os"
	"testing"

	"golang.org/x/sys/unix"
)

func TestAbstractUnixProtectFdRoundTrip(t *testing.T) {
	sockName := fmt.Sprintf("enpguard_protect_test_%d", os.Getpid())

	srvFd, err := unix.Socket(unix.AF_UNIX, unix.SOCK_STREAM|unix.SOCK_CLOEXEC, 0)
	if err != nil {
		t.Fatalf("server socket: %v", err)
	}
	defer unix.Close(srvFd)

	if err := unix.Bind(srvFd, &unix.SockaddrUnix{Name: "\x00" + sockName}); err != nil {
		t.Fatalf("bind abstract socket: %v", err)
	}
	if err := unix.Listen(srvFd, 4); err != nil {
		t.Fatalf("listen: %v", err)
	}

	errCh := make(chan error, 1)
	go func() {
		connFd, _, err := unix.Accept(srvFd)
		if err != nil {
			errCh <- fmt.Errorf("accept: %w", err)
			return
		}
		defer unix.Close(connFd)

		ucred, err := unix.GetsockoptUcred(connFd, unix.SOL_SOCKET, unix.SO_PEERCRED)
		if err != nil {
			errCh <- fmt.Errorf("SO_PEERCRED: %w", err)
			return
		}
		if int(ucred.Uid) != os.Getuid() {
			errCh <- fmt.Errorf("unexpected peer uid %d != %d", ucred.Uid, os.Getuid())
			return
		}

		buf := make([]byte, 16)
		oob := make([]byte, unix.CmsgSpace(4))
		_, oobn, _, _, err := unix.Recvmsg(connFd, buf, oob, 0)
		if err != nil {
			errCh <- fmt.Errorf("recvmsg: %w", err)
			return
		}
		cmsgs, err := unix.ParseSocketControlMessage(oob[:oobn])
		if err != nil || len(cmsgs) == 0 {
			errCh <- fmt.Errorf("parse cmsg: %v (len=%d)", err, len(cmsgs))
			return
		}
		fds, err := unix.ParseUnixRights(&cmsgs[0])
		if err != nil || len(fds) != 1 {
			errCh <- fmt.Errorf("parse rights: %v (fds=%v)", err, fds)
			return
		}
		_ = unix.Close(fds[0])
		_, err = unix.Write(connFd, []byte{0x00})
		errCh <- err
	}()

	// Create a dummy socket fd to protect
	targetFd, err := unix.Socket(unix.AF_INET, unix.SOCK_DGRAM|unix.SOCK_CLOEXEC, 0)
	if err != nil {
		t.Fatalf("target socket: %v", err)
	}
	defer unix.Close(targetFd)

	ConfigureProtect(sockName, nil)
	defer ClearProtect()

	if err := ProtectFd(targetFd); err != nil {
		t.Fatalf("ProtectFd failed: %v", err)
	}
	if srvErr := <-errCh; srvErr != nil {
		t.Fatalf("server error: %v", srvErr)
	}
}
